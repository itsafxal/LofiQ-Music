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
import com.lofiq.core.datastore.LofiQPreferences
import com.lofiq.core.model.AudioQuality
import com.lofiq.core.model.PlaybackRepeatMode
import com.lofiq.core.model.Song
import com.lofiq.resolver.cache.ResolutionCache
import com.lofiq.resolver.core.ResolveRequest
import com.lofiq.resolver.core.ResolutionResult
import com.lofiq.resolver.core.ResolverException
import com.lofiq.resolver.manager.ResolverManager
import com.lofiq.resolver.prefetch.PrefetchManager
import io.mockk.coEvery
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
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * Regression tests for Bug #2:
 * Ensures switching from playing Song A -> failing/loading Song B/C immediately clears Song A
 * from ExoPlayer so old audio never keeps playing, UI never reports Song A as active, and
 * seekbar/play commands never control stale audio.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class Bug2AudioDesyncRegressionTest {

    private class FakeSlot(val name: String, val sessionId: Int) {
        val listeners = mutableListOf<Player.Listener>()
        val items = mutableListOf<MediaItem>()
        var volume: Float = 1f
        var playWhenReady: Boolean = false
        var playbackState: Int = Player.STATE_IDLE
        var isPlaying: Boolean = false
        var positionMs: Long = 0L
        var durationMs: Long = 275_000L
        var bufferedMs: Long = 30_000L
        var repeatMode: Int = Player.REPEAT_MODE_OFF
        val seekCalls = mutableListOf<Long>()

        fun setPlayWhenReadyInternal(value: Boolean, reason: Int) {
            if (playWhenReady == value) return
            playWhenReady = value
            updateIsPlaying()
            listeners.toList().forEach { it.onPlayWhenReadyChanged(value, reason) }
        }

        fun updateIsPlaying() {
            val next = playWhenReady && playbackState == Player.STATE_READY
            if (isPlaying != next) {
                isPlaying = next
                listeners.toList().forEach { it.onIsPlayingChanged(next) }
            }
        }
    }

    private fun createFakePlayer(state: FakeSlot): ExoPlayer {
        val player = mockk<ExoPlayer>(relaxed = true)
        every { player.audioSessionId } returns state.sessionId
        every { player.addListener(any()) } answers { state.listeners.add(firstArg()) }
        every { player.removeListener(any()) } answers { state.listeners.remove(firstArg()) }
        every { player.volume } answers { state.volume }
        every { player.volume = any() } answers { state.volume = firstArg() }
        every { player.playWhenReady } answers { state.playWhenReady }
        every { player.playWhenReady = any() } answers {
            state.setPlayWhenReadyInternal(firstArg(), Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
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
            if (secondArg<Boolean>()) state.positionMs = 0L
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
        every { player.seekTo(any<Long>()) } answers {
            val p = firstArg<Long>()
            state.positionMs = p
            state.seekCalls.add(p)
        }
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
    private lateinit var slotA: FakeSlot
    private lateinit var slotB: FakeSlot
    private lateinit var resolverManager: ResolverManager
    private lateinit var engine: PlaybackEngine

    private fun makeSong(id: String, durationSec: Long = 275L) = Song(
        id = id,
        title = "Title $id",
        artist = "Artist $id",
        durationSeconds = durationSec,
        providerId = "jiosaavn"
    )

    private fun createEngine(networkOnline: Boolean = true): PlaybackEngine {
        val context = mockk<Context>(relaxed = true)
        every { context.filesDir } returns tempDir
        every { context.getExternalFilesDir(any()) } returns tempDir

        val prefs = mockk<LofiQPreferences>(relaxed = true)
        every { prefs.repeatMode } returns MutableStateFlow(PlaybackRepeatMode.OFF)
        every { prefs.shuffleEnabled } returns MutableStateFlow(false)
        every { prefs.crossfadeDurationSec } returns MutableStateFlow(0)
        every { prefs.audioQuality } returns MutableStateFlow(AudioQuality.HIGH)
        every { prefs.wasExplicitlyStopped } returns MutableStateFlow(true)
        every { prefs.lastPlayedPositionMs } returns MutableStateFlow(0L)

        val nqm = mockk<NetworkQualityMonitor>(relaxed = true)
        every { nqm.getEffectiveQuality(any()) } answers { firstArg() }
        every { nqm.connectivityToken() } returns if (networkOnline) "ONLINE" else "OFFLINE"

        val afm = mockk<PlaybackAudioFocusManager>(relaxed = true)
        every { afm.requestAudioFocus() } returns true
        every { afm.ensureAudioFocus() } returns true
        every { afm.isAudioFocusHeld } returns true

        return PlaybackEngine(
            context = context,
            playerSlotA = createFakePlayer(slotA),
            playerSlotB = createFakePlayer(slotB),
            audioRoutingManager = mockk(relaxed = true),
            resolverManager = resolverManager,
            resolutionCache = mockk(relaxed = true),
            prefetchManager = mockk(relaxed = true),
            youTubeMetadataProvider = null,
            songDao = mockk(relaxed = true),
            favoriteDao = mockk(relaxed = true),
            historyDao = mockk(relaxed = true),
            queueSnapshotDao = mockk(relaxed = true),
            preferences = prefs,
            networkQualityMonitor = nqm,
            lyricsRepository = null,
            dispatchers = testDispatchers,
            audioFocusManager = afm,
            wakeLockManager = mockk(relaxed = true),
            screenStateMonitor = mockk(relaxed = true),
            diagnosticLogger = mockk(relaxed = true),
            audioEffectsController = mockk(relaxed = true)
        )
    }

    @Before
    fun setup() {
        tempDir = Files.createTempDirectory("lofiq_bug2_test").toFile()
        mockkStatic(Uri::class)
        every { Uri.parse(any()) } returns mockk(relaxed = true)
        mockkStatic(Environment::class)
        every { Environment.getExternalStoragePublicDirectory(any()) } returns tempDir

        slotA = FakeSlot("A", 111)
        slotB = FakeSlot("B", 222)
        resolverManager = mockk(relaxed = true)
        engine = createEngine()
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
            runCatching { engine.release() }
            runCurrent()
        }
    }

    @Test
    fun `switching from playing Song A to unavailable Song B immediately stops Song A and never resumes Song A on C or seek`() = runEngineTest {
        val songA = makeSong("song_a")
        val songB = makeSong("song_b")
        val songC = makeSong("song_c")
        val songCGate = CompletableDeferred<ResolutionResult>()

        coEvery { resolverManager.resolve(match { it.songId == "song_a" }) } returns ResolutionResult(
            songId = "song_a",
            streamUrl = "https://cdn.lofiq.test/a.m4a",
            providerId = "jiosaavn",
            quality = AudioQuality.HIGH,
            bitrateKbps = 320,
            mimeType = "audio/mp4"
        )
        coEvery { resolverManager.resolve(match { it.songId == "song_b" }) } throws
            ResolverException.SourceUnavailable("song_b", "Stream not found")
        coEvery { resolverManager.resolve(match { it.songId == "song_c" }) } coAnswers {
            songCGate.await()
        }

        // 1. Start playing Song A and advance to 30 seconds
        engine.playSong(songA)
        runCurrent()
        assertTrue(slotA.isPlaying)
        assertEquals("song_a", slotA.items.firstOrNull()?.mediaId)
        slotA.positionMs = 30_000L
        advanceTimeBy(250L)
        assertEquals(30_000L, engine.playbackProgress.value.positionMs)

        // 2. Switch to Song B which fails with unavailable error
        engine.playSong(songB)
        runCurrent()

        assertFalse("Old Song A must stop playing immediately when Song B fails", slotA.isPlaying)
        assertEquals("Old Song A must be cleared from ExoPlayer", 0, slotA.items.size)
        assertNull(slotA.items.firstOrNull())
        assertEquals("This song is currently unavailable.", engine.playerState.value.errorMessage)
        assertEquals(0L, engine.playbackProgress.value.positionMs)

        // 3. Switching to Song C while it resolves must never surface Song A's 30s progress or accept seeks onto Song A
        engine.playSong(songC)
        runCurrent()
        assertFalse(slotA.isPlaying)
        assertEquals("song_c", engine.currentSongFlow.value?.id)
        assertEquals(0L, engine.playbackProgress.value.positionMs)

        val seekCountBefore = slotA.seekCalls.size
        engine.seekTo(62_000L)
        runCurrent()
        assertEquals("Seek while Song C is not yet loaded must not seek stale player media", seekCountBefore, slotA.seekCalls.size)

        // 4. Complete Song C resolution -> Song C loads & plays cleanly from 0ms
        songCGate.complete(
            ResolutionResult(
                songId = "song_c",
                streamUrl = "https://cdn.lofiq.test/c.m4a",
                providerId = "jiosaavn",
                quality = AudioQuality.HIGH,
                bitrateKbps = 320,
                mimeType = "audio/mp4"
            )
        )
        runCurrent()

        assertEquals("song_c", slotA.items.firstOrNull()?.mediaId)
        assertTrue("Song C must now be actively playing", slotA.isPlaying)
        assertEquals(0L, slotA.positionMs)
    }

    @Test
    fun `tapping play after failed Song B retries Song B instead of playing stale Song A`() = runEngineTest {
        val songA = makeSong("song_a")
        val songB = makeSong("song_b")

        coEvery { resolverManager.resolve(match { it.songId == "song_a" }) } returns ResolutionResult(
            songId = "song_a",
            streamUrl = "https://cdn.lofiq.test/a.m4a",
            providerId = "jiosaavn",
            quality = AudioQuality.HIGH,
            bitrateKbps = 320,
            mimeType = "audio/mp4"
        )
        var bAttempts = 0
        coEvery { resolverManager.resolve(match { it.songId == "song_b" }) } coAnswers {
            bAttempts++
            if (bAttempts == 1) {
                throw ResolverException.SourceUnavailable("song_b", "Temporary miss")
            }
            ResolutionResult(
                songId = "song_b",
                streamUrl = "https://cdn.lofiq.test/b.m4a",
                providerId = "jiosaavn",
                quality = AudioQuality.HIGH,
                bitrateKbps = 320,
                mimeType = "audio/mp4"
            )
        }

        engine.playSong(songA)
        runCurrent()
        assertTrue(slotA.isPlaying)

        engine.playSong(songB)
        runCurrent()
        assertFalse(slotA.isPlaying)
        assertEquals("This song is currently unavailable.", engine.playerState.value.errorMessage)

        // Tapping play must re-resolve Song B rather than playing Song A
        engine.play()
        runCurrent()
        assertEquals(2, bAttempts)
        assertEquals("song_b", slotA.items.firstOrNull()?.mediaId)
        assertTrue(slotA.isPlaying)
    }
}
