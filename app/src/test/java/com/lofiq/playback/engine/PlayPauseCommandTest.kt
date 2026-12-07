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
import com.lofiq.core.database.dao.PlaybackHistoryDao
import com.lofiq.core.database.dao.QueueSnapshotDao
import com.lofiq.core.database.dao.SongDao
import com.lofiq.core.database.entities.QueueSnapshotEntity
import com.lofiq.core.database.entities.SongEntity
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
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * Regression suite for Play/Pause command execution, Media3 ExoPlayer listener synchronization,
 * PlaybackIntent preservation, and rapid toggle reliability.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PlayPauseCommandTest {

    private class FakeExoSlot(val name: String, val sessionId: Int) {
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

        fun setPlayWhenReadyInternal(value: Boolean, reason: Int) {
            if (playWhenReady == value) return
            playWhenReady = value
            updateIsPlaying()
            listeners.toList().forEach { it.onPlayWhenReadyChanged(value, reason) }
        }

        fun updateIsPlaying() {
            val nextIsPlaying = playWhenReady && playbackState == Player.STATE_READY
            if (isPlaying != nextIsPlaying) {
                isPlaying = nextIsPlaying
                listeners.toList().forEach { it.onIsPlayingChanged(nextIsPlaying) }
            }
        }
    }

    private fun createRealisticMockExoPlayer(state: FakeExoSlot): ExoPlayer {
        val player = mockk<ExoPlayer>(relaxed = true)
        every { player.audioSessionId } returns state.sessionId
        every { player.addListener(any()) } answers { state.listeners.add(firstArg()) }
        every { player.removeListener(any()) } answers { state.listeners.remove(firstArg()) }
        every { player.volume } answers { state.volume }
        every { player.volume = any() } answers { state.volume = firstArg() }
        every { player.playWhenReady } answers { state.playWhenReady }
        every { player.playWhenReady = any() } answers {
            state.setPlayWhenReadyInternal(
                firstArg(),
                Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST
            )
        }
        every { player.playbackState } answers { state.playbackState }
        every { player.isPlaying } answers { state.isPlaying }
        every { player.currentPosition } answers { state.positionMs }
        every { player.duration } answers { state.durationMs }
        every { player.bufferedPosition } answers { state.bufferedMs }
        every { player.mediaItemCount } answers { state.items.size }
        every { player.currentMediaItem } answers { state.items.firstOrNull() }
        every { player.repeatMode } answers { state.repeatMode }
        every { player.repeatMode = any() } answers { state.repeatMode = firstArg() }

        every { player.setMediaItem(any(), any<Boolean>()) } answers {
            state.items.clear()
            state.items.add(firstArg())
            if (secondArg<Boolean>()) {
                state.positionMs = 0L
            }
        }
        every { player.setMediaItem(any(), any<Long>()) } answers {
            state.items.clear()
            state.items.add(firstArg())
            state.positionMs = secondArg()
        }
        every { player.prepare() } answers {
            state.playbackState = Player.STATE_READY
            state.updateIsPlaying()
            state.listeners.toList().forEach { it.onPlaybackStateChanged(Player.STATE_READY) }
        }
        every { player.play() } answers {
            state.setPlayWhenReadyInternal(true, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
        }
        every { player.pause() } answers {
            state.setPlayWhenReadyInternal(false, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
        }
        every { player.stop() } answers {
            state.setPlayWhenReadyInternal(false, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            state.playbackState = Player.STATE_IDLE
            state.updateIsPlaying()
            state.listeners.toList().forEach { it.onPlaybackStateChanged(Player.STATE_IDLE) }
        }
        every { player.clearMediaItems() } answers { state.items.clear() }
        every { player.seekTo(any<Long>()) } answers { state.positionMs = firstArg() }
        return player
    }

    private val testDispatcher = StandardTestDispatcher()
    private val testDispatchers = object : DispatcherProvider {
        override val main: CoroutineDispatcher = testDispatcher
        override val io: CoroutineDispatcher = testDispatcher
        override val default: CoroutineDispatcher = testDispatcher
        override val unconfined: CoroutineDispatcher = testDispatcher
    }

    private lateinit var tempDir: File
    private lateinit var slotA: FakeExoSlot
    private lateinit var slotB: FakeExoSlot
    private lateinit var playerSlotA: ExoPlayer
    private lateinit var playerSlotB: ExoPlayer
    private lateinit var audioFocusManager: PlaybackAudioFocusManager
    private lateinit var wakeLockManager: PlaybackWakeLockManager
    private lateinit var resolverManager: ResolverManager
    private lateinit var prefs: LofiQPreferences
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

    private fun songEntity(id: String, durationSec: Long = 180L) = SongEntity(
        id = id,
        title = "Track $id",
        artist = "Artist $id",
        album = "Album $id",
        durationSeconds = durationSec,
        artworkUrl = "",
        highResArtworkUrl = "",
        sourceUrl = "",
        providerId = "jiosaavn",
        quality = "HIGH",
        addedAt = 1L
    )

    private fun createEngine(
        queueDao: QueueSnapshotDao = mockk(relaxed = true),
        wasExplicitlyStopped: Boolean = false,
        lastPosMs: Long = 0L
    ): PlaybackEngine {
        val context = mockk<Context>(relaxed = true)
        every { context.filesDir } returns tempDir
        every { context.getExternalFilesDir(any()) } returns tempDir

        every { prefs.repeatMode } returns MutableStateFlow(PlaybackRepeatMode.OFF)
        every { prefs.shuffleEnabled } returns MutableStateFlow(false)
        every { prefs.crossfadeDurationSec } returns MutableStateFlow(8)
        every { prefs.audioQuality } returns MutableStateFlow(AudioQuality.HIGH)
        every { prefs.wasExplicitlyStopped } returns MutableStateFlow(wasExplicitlyStopped)
        every { prefs.lastPlayedPositionMs } returns MutableStateFlow(lastPosMs)

        return PlaybackEngine(
            context = context,
            playerSlotA = playerSlotA,
            playerSlotB = playerSlotB,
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
            networkQualityMonitor = mockk<NetworkQualityMonitor>(relaxed = true).apply {
                every { getEffectiveQuality(any()) } answers { firstArg() }
            },
            lyricsRepository = null,
            dispatchers = testDispatchers,
            audioFocusManager = audioFocusManager,
            wakeLockManager = wakeLockManager,
            screenStateMonitor = mockk(relaxed = true),
            diagnosticLogger = mockk(relaxed = true),
            audioEffectsController = mockk(relaxed = true)
        )
    }

    @Before
    fun setup() {
        tempDir = Files.createTempDirectory("lofiq_play_pause_test").toFile()
        mockkStatic(Uri::class)
        every { Uri.parse(any()) } returns mockk(relaxed = true)
        mockkStatic(Environment::class)
        every { Environment.getExternalStoragePublicDirectory(any()) } returns tempDir

        slotA = FakeExoSlot("A", sessionId = 111)
        slotB = FakeExoSlot("B", sessionId = 222)
        playerSlotA = createRealisticMockExoPlayer(slotA)
        playerSlotB = createRealisticMockExoPlayer(slotB)

        audioFocusManager = mockk(relaxed = true)
        every { audioFocusManager.requestAudioFocus() } returns true
        every { audioFocusManager.ensureAudioFocus() } returns true
        every { audioFocusManager.isAudioFocusHeld } returns true

        wakeLockManager = mockk(relaxed = true)
        prefs = mockk(relaxed = true)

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
        engine = createEngine()
    }

    @After
    fun tearDown() {
        runCatching { engine.release() }
        unmockkStatic(Uri::class)
        unmockkStatic(Environment::class)
        tempDir.deleteRecursively()
    }

    private fun runEngineTest(
        vararg extraEngines: () -> PlaybackEngine?,
        block: suspend TestScope.() -> Unit
    ) = runTest(testDispatcher) {
        try {
            block()
        } finally {
            extraEngines.forEach { provider -> runCatching { provider()?.release() } }
            runCatching { engine.release() }
            runCurrent()
        }
    }

    @Test
    fun `togglePlayPause pauses active playback without onPlayWhenReadyChanged reverting it`() = runEngineTest {
        engine.playQueue(listOf(song("1")), 0)
        runCurrent()

        assertTrue(slotA.isPlaying)
        assertTrue(slotA.playWhenReady)
        assertEquals(PlaybackIntent.PLAY, engine.getPlaybackIntent())
        assertTrue(engine.isPlayingFlow.value)
        assertTrue(engine.playerState.value.isPlaying)

        // Tap Play/Pause while playing
        engine.togglePlayPause()
        runCurrent()

        assertFalse("Active ExoPlayer must be paused", slotA.isPlaying)
        assertFalse("playWhenReady must remain false after pause", slotA.playWhenReady)
        assertEquals(PlaybackIntent.USER_PAUSED, engine.getPlaybackIntent())
        assertEquals(PlaybackIntent.USER_PAUSED, engine.playerState.value.playbackIntent)
        assertFalse("isPlayingFlow must stay synced to false", engine.isPlayingFlow.value)
        assertFalse("playerState.isPlaying must stay synced to false", engine.playerState.value.isPlaying)
        verify(exactly = 1) { audioFocusManager.abandonAudioFocus() }
        verify(atLeast = 1) { wakeLockManager.releaseAll() }
    }

    @Test
    fun `togglePlayPause resumes paused track from exact position and restores PLAY intent`() = runEngineTest {
        val s1 = song("1")
        val s2 = song("2")
        engine.playQueue(listOf(s1, s2), 0)
        runCurrent()

        slotA.positionMs = 42_500L
        engine.togglePlayPause()
        runCurrent()
        assertFalse(slotA.isPlaying)
        assertEquals(PlaybackIntent.USER_PAUSED, engine.getPlaybackIntent())

        // Tap Play/Pause again to resume
        engine.togglePlayPause()
        runCurrent()

        assertTrue("Active ExoPlayer must resume playing", slotA.isPlaying)
        assertTrue(slotA.playWhenReady)
        assertEquals(42_500L, slotA.positionMs)
        assertEquals(PlaybackIntent.PLAY, engine.getPlaybackIntent())
        assertEquals(PlaybackIntent.PLAY, engine.playerState.value.playbackIntent)
        assertTrue(engine.isPlayingFlow.value)
        assertTrue(engine.playerState.value.isPlaying)

        // Verify next-track gapless handover respects restored PLAY intent
        slotA.positionMs = 12_000L
        advanceTimeBy(300L)
        runCurrent()
        assertEquals("s2".replace("s", ""), slotB.items.firstOrNull()?.mediaId)

        slotA.positionMs = 173_000L
        advanceTimeBy(300L)
        runCurrent()
        advanceTimeBy(8_500L)
        runCurrent()

        assertSame(playerSlotB, engine.activePlayer)
        assertTrue("Next track must continue playing after toggle resume", slotB.isPlaying)
    }

    @Test
    fun `togglePlayPause starts cold-boot restored track from saved position`() {
        var coldEngine: PlaybackEngine? = null
        runEngineTest({ coldEngine }) {
            engine.release()
            val qDao = mockk<QueueSnapshotDao>(relaxed = true)
            coEvery { qDao.getSnapshotItems() } returns listOf(QueueSnapshotEntity("101", 0, isCurrent = true))
            coEvery { qDao.getPersistedQueue() } returns listOf(songEntity("101"))

            val created = createEngine(queueDao = qDao, wasExplicitlyStopped = false, lastPosMs = 67_000L)
            coldEngine = created
            runCurrent()

            assertFalse(created.isPlayingFlow.value)
            assertFalse(created.playerState.value.isPlaying)
            assertEquals(PlaybackIntent.USER_PAUSED, created.getPlaybackIntent())

            created.togglePlayPause()
            runCurrent()

            assertTrue(slotA.isPlaying)
            assertEquals(67_000L, slotA.positionMs)
            assertEquals(PlaybackIntent.PLAY, created.getPlaybackIntent())
            assertTrue(created.isPlayingFlow.value)
            assertTrue(created.playerState.value.isPlaying)
        }
    }

    @Test
    fun `togglePlayPause pauses during in-flight stream resolution without starting playback afterwards`() = runEngineTest {
        val resolveGate = CompletableDeferred<ResolutionResult>()
        coEvery { resolverManager.resolve(any()) } coAnswers { resolveGate.await() }

        engine.playSong(song("1"))
        runCurrent()

        assertTrue(engine.isPlayingFlow.value)
        assertTrue(engine.playerState.value.isPlaying)
        assertTrue(engine.playerState.value.isBuffering)

        // User taps Pause while stream is still resolving
        engine.togglePlayPause()
        runCurrent()

        assertEquals(PlaybackIntent.USER_PAUSED, engine.getPlaybackIntent())
        assertFalse(engine.isPlayingFlow.value)
        assertFalse(engine.playerState.value.isPlaying)
        assertFalse(engine.playerState.value.isBuffering)

        // Even if resolver finishes later, cancelled/paused job must not start playback
        resolveGate.complete(
            ResolutionResult(
                songId = "1",
                streamUrl = "https://cdn.lofiq.test/1.m4a",
                providerId = "jiosaavn",
                quality = AudioQuality.HIGH,
                bitrateKbps = 320,
                mimeType = "audio/mp4"
            )
        )
        runCurrent()

        assertFalse("Player must stay paused if user paused during resolution", slotA.isPlaying)
        assertFalse(slotA.playWhenReady)
        assertEquals(PlaybackIntent.USER_PAUSED, engine.getPlaybackIntent())
    }

    @Test
    fun `togglePlayPause pauses active buffering player instead of restarting track`() = runEngineTest {
        engine.playQueue(listOf(song("1")), 0)
        runCurrent()

        // Simulate mid-track rebuffering (playWhenReady=true, playbackState=STATE_BUFFERING, isPlaying=false)
        slotA.positionMs = 55_000L
        slotA.playbackState = Player.STATE_BUFFERING
        slotA.updateIsPlaying()
        slotA.listeners.toList().forEach { it.onPlaybackStateChanged(Player.STATE_BUFFERING) }
        runCurrent()

        assertFalse(slotA.isPlaying)
        assertTrue(slotA.playWhenReady)

        engine.togglePlayPause()
        runCurrent()

        assertFalse("Buffering player must pause on toggle", slotA.playWhenReady)
        assertEquals(PlaybackIntent.USER_PAUSED, engine.getPlaybackIntent())
        assertFalse(engine.isPlayingFlow.value)
        assertFalse(engine.playerState.value.isPlaying)
        assertEquals(55_000L, slotA.positionMs)
    }

    @Test
    fun `rapid repeated togglePlayPause bursts execute deterministically without state drift`() = runEngineTest {
        engine.playQueue(listOf(song("1")), 0)
        runCurrent()
        assertTrue(slotA.isPlaying)

        // 5 rapid toggles: Pause -> Play -> Pause -> Play -> Pause
        repeat(5) {
            engine.togglePlayPause()
        }
        runCurrent()

        assertFalse("Odd number of toggles from playing must end paused", slotA.isPlaying)
        assertFalse(slotA.playWhenReady)
        assertEquals(PlaybackIntent.USER_PAUSED, engine.getPlaybackIntent())
        assertFalse(engine.isPlayingFlow.value)
        assertFalse(engine.playerState.value.isPlaying)

        // 2 more rapid toggles: Play -> Pause -> ends paused; then 1 more: Play
        engine.togglePlayPause()
        engine.togglePlayPause()
        engine.togglePlayPause()
        runCurrent()

        assertTrue("Final toggle must resume playback cleanly", slotA.isPlaying)
        assertTrue(slotA.playWhenReady)
        assertEquals(PlaybackIntent.PLAY, engine.getPlaybackIntent())
        assertTrue(engine.isPlayingFlow.value)
        assertTrue(engine.playerState.value.isPlaying)
    }

    @Test
    fun `explicit play and pause commands stay synchronized with togglePlayPause and MediaSession state`() = runEngineTest {
        engine.playQueue(listOf(song("1")), 0)
        runCurrent()
        assertTrue(slotA.isPlaying)

        // Simulate MediaSession pause()
        engine.pause()
        runCurrent()
        assertFalse(slotA.isPlaying)
        assertFalse(engine.isPlayingFlow.value)
        assertEquals(PlaybackIntent.USER_PAUSED, engine.getPlaybackIntent())

        // UI togglePlayPause() should resume
        engine.togglePlayPause()
        runCurrent()
        assertTrue(slotA.isPlaying)
        assertTrue(engine.isPlayingFlow.value)
        assertEquals(PlaybackIntent.PLAY, engine.getPlaybackIntent())

        // UI togglePlayPause() should pause, and MediaSession play() should resume
        engine.togglePlayPause()
        runCurrent()
        assertFalse(slotA.isPlaying)
        engine.play()
        runCurrent()
        assertTrue(slotA.isPlaying)
        assertTrue(engine.isPlayingFlow.value)
        assertEquals(PlaybackIntent.PLAY, engine.getPlaybackIntent())
    }
}
