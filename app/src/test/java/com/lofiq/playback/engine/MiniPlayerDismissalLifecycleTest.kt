package com.lofiq.playback.engine

import android.content.Context
import android.net.Uri
import android.os.Environment
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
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
import com.lofiq.resolver.core.ResolveRequest
import com.lofiq.resolver.core.ResolutionResult
import com.lofiq.resolver.manager.ResolverManager
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * Regression suite for MiniPlayer swipe-to-dismiss -> subsequent song selection lifecycle:
 * verifies currentSongFlow / isPlayingFlow / playerState / playbackSessionGeneration synchronization,
 * stale dismissal rejection under rapid selection, and cold-boot restoration interaction.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MiniPlayerDismissalLifecycleTest {

    private class FakeExoSlot(val sessionId: Int) {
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
            val next = playWhenReady && playbackState == Player.STATE_READY
            if (isPlaying != next) {
                isPlaying = next
                listeners.toList().forEach { it.onIsPlayingChanged(next) }
            }
        }
    }

    private fun createMockExoPlayer(state: FakeExoSlot): ExoPlayer {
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
    private lateinit var resolverManager: ResolverManager
    private lateinit var prefs: LofiQPreferences
    private lateinit var queueSnapshotDao: QueueSnapshotDao
    private lateinit var explicitlyStoppedFlow: MutableStateFlow<Boolean>
    private lateinit var engine: PlaybackEngine

    private fun song(id: String) = Song(
        id = id,
        title = "Song $id",
        artist = "Artist $id",
        album = "Album $id",
        durationSeconds = 180L,
        artworkUrl = "https://art.test/$id.jpg",
        highResArtworkUrl = "https://art.test/${id}_hq.jpg",
        sourceUrl = "",
        providerId = "jiosaavn"
    )

    private fun songEntity(id: String) = SongEntity(
        id = id,
        title = "Song $id",
        artist = "Artist $id",
        album = "Album $id",
        durationSeconds = 180L,
        artworkUrl = "https://art.test/$id.jpg",
        highResArtworkUrl = "https://art.test/${id}_hq.jpg",
        sourceUrl = "",
        providerId = "jiosaavn",
        quality = "HIGH",
        addedAt = 1L
    )

    private fun buildEngine(
        queueDao: QueueSnapshotDao = queueSnapshotDao,
        lastPosMs: Long = 0L
    ): PlaybackEngine {
        val context = mockk<Context>(relaxed = true)
        every { context.filesDir } returns tempDir
        every { context.getExternalFilesDir(any()) } returns tempDir

        val audioFocusManager = mockk<PlaybackAudioFocusManager>(relaxed = true)
        every { audioFocusManager.requestAudioFocus() } returns true
        every { audioFocusManager.ensureAudioFocus() } returns true
        every { audioFocusManager.isAudioFocusHeld } returns true

        every { prefs.repeatMode } returns MutableStateFlow(PlaybackRepeatMode.OFF)
        every { prefs.shuffleEnabled } returns MutableStateFlow(false)
        every { prefs.crossfadeDurationSec } returns MutableStateFlow(8)
        every { prefs.audioQuality } returns MutableStateFlow(AudioQuality.HIGH)
        every { prefs.wasExplicitlyStopped } returns explicitlyStoppedFlow
        every { prefs.lastPlayedPositionMs } returns MutableStateFlow(lastPosMs)
        coEvery { prefs.setExplicitlyStopped(any()) } answers {
            explicitlyStoppedFlow.value = firstArg()
        }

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
            wakeLockManager = mockk(relaxed = true),
            screenStateMonitor = mockk(relaxed = true),
            diagnosticLogger = mockk(relaxed = true),
            audioEffectsController = mockk(relaxed = true)
        )
    }

    @Before
    fun setup() {
        tempDir = Files.createTempDirectory("lofiq_miniplayer_dismiss_test").toFile()
        mockkStatic(Uri::class)
        every { Uri.parse(any()) } returns mockk(relaxed = true)
        mockkStatic(Environment::class)
        every { Environment.getExternalStoragePublicDirectory(any()) } returns tempDir

        slotA = FakeExoSlot(sessionId = 111)
        slotB = FakeExoSlot(sessionId = 222)
        playerSlotA = createMockExoPlayer(slotA)
        playerSlotB = createMockExoPlayer(slotB)

        prefs = mockk(relaxed = true)
        queueSnapshotDao = mockk(relaxed = true)
        explicitlyStoppedFlow = MutableStateFlow(false)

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

        engine = buildEngine()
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
    fun `select Song A then dismiss MiniPlayer then select Song B restores currentSongFlow and playbackSessionGeneration`() = runEngineTest {
        val songA = song("pavazha_malli")
        val songB = song("song_b")

        engine.playQueue(listOf(songA, songB), startIndex = 0)
        runCurrent()

        assertEquals(songA.id, engine.currentSongFlow.value?.id)
        assertTrue(engine.isPlayingFlow.value)
        val genDuringA = engine.playbackSessionGeneration.value

        // Swipe-to-dismiss MiniPlayer
        engine.stopIfSessionMatches(genDuringA)
        runCurrent()

        assertNull("currentSongFlow must become null on MiniPlayer dismiss stop", engine.currentSongFlow.value)
        assertNull(engine.currentTrackIdFlow.value)
        assertNull(engine.playerState.value.currentSong)
        assertFalse(engine.isPlayingFlow.value)
        assertFalse(engine.playerState.value.isPlaying)
        assertEquals(0L, engine.playbackProgress.value.positionMs)
        val genAfterDismiss = engine.playbackSessionGeneration.value
        assertNotEquals(genDuringA, genAfterDismiss)

        // Select Song B from HomeScreen
        engine.playQueue(listOf(songB), startIndex = 0)
        runCurrent()

        assertEquals(songB.id, engine.currentSongFlow.value?.id)
        assertEquals(songB.id, engine.currentTrackIdFlow.value)
        assertEquals(songB.id, engine.playerState.value.currentSong?.id)
        assertTrue(engine.isPlayingFlow.value)
        assertTrue(engine.playerState.value.isPlaying)
        assertTrue(slotA.isPlaying)
        assertNotEquals(genAfterDismiss, engine.playbackSessionGeneration.value)
    }

    @Test
    fun `select Song A then dismiss MiniPlayer then select Song A again restores MiniPlayer cleanly`() = runEngineTest {
        val songA = song("pavazha_malli")

        engine.playSong(songA)
        runCurrent()
        val gen1 = engine.playbackSessionGeneration.value
        assertEquals(songA.id, engine.currentSongFlow.value?.id)

        engine.stopIfSessionMatches(gen1)
        runCurrent()
        assertNull(engine.currentSongFlow.value)
        val genAfterStop = engine.playbackSessionGeneration.value

        // Re-select the exact same Song A
        engine.playSong(songA)
        runCurrent()

        assertEquals(songA.id, engine.currentSongFlow.value?.id)
        assertEquals(songA.id, engine.playerState.value.currentSong?.id)
        assertTrue(engine.isPlayingFlow.value)
        assertTrue(engine.playerState.value.isPlaying)
        assertTrue(engine.playbackSessionGeneration.value > genAfterStop)
    }

    @Test
    fun `repeated MiniPlayer dismissal and song selection works across multiple cycles`() = runEngineTest {
        val songs = listOf(song("1"), song("2"), song("3"), song("4"))

        for (s in songs) {
            engine.playQueue(songs, startIndex = songs.indexOf(s))
            runCurrent()
            assertEquals(s.id, engine.currentSongFlow.value?.id)
            assertTrue(engine.isPlayingFlow.value)

            val activeGen = engine.playbackSessionGeneration.value
            engine.stopIfSessionMatches(activeGen)
            runCurrent()

            assertNull(engine.currentSongFlow.value)
            assertFalse(engine.isPlayingFlow.value)
            assertNull(engine.playerState.value.currentSong)
        }

        // Final selection remains active
        engine.playSong(songs.first())
        runCurrent()
        assertEquals("1", engine.currentSongFlow.value?.id)
        assertTrue(engine.isPlayingFlow.value)
    }

    @Test
    fun `stale asynchronous dismissal callback cannot stop or hide newly selected song`() = runEngineTest {
        val songA = song("a")
        val songB = song("b")

        engine.playQueue(listOf(songA), 0)
        runCurrent()
        val staleSwipeGen = engine.playbackSessionGeneration.value

        // User rapidly taps Song B before MiniPlayer dismissal animation finished callback runs
        engine.playQueue(listOf(songB), 0)
        runCurrent()

        val activeGenForB = engine.playbackSessionGeneration.value
        assertNotEquals(staleSwipeGen, activeGenForB)
        assertEquals(songB.id, engine.currentSongFlow.value?.id)
        assertTrue(engine.isPlayingFlow.value)

        // Late onDismiss callback for Song A fires now
        engine.stopIfSessionMatches(staleSwipeGen)
        runCurrent()

        assertEquals("Song B must remain active when stale dismissal arrives", songB.id, engine.currentSongFlow.value?.id)
        assertEquals(songB.id, engine.playerState.value.currentSong?.id)
        assertTrue("Playback must continue uninterrupted", slotA.isPlaying)
        assertTrue(engine.isPlayingFlow.value)
        assertEquals(activeGenForB, engine.playbackSessionGeneration.value)
    }

    @Test
    fun `normal pause and resume keeps currentSongFlow non-null so MiniPlayer remains visible`() = runEngineTest {
        val songA = song("a")
        engine.playSong(songA)
        runCurrent()

        val genBeforePause = engine.playbackSessionGeneration.value
        engine.togglePlayPause()
        runCurrent()

        assertFalse(engine.isPlayingFlow.value)
        assertEquals(songA.id, engine.currentSongFlow.value?.id)
        assertEquals(songA.id, engine.playerState.value.currentSong?.id)
        assertEquals(genBeforePause, engine.playbackSessionGeneration.value)

        engine.togglePlayPause()
        runCurrent()

        assertTrue(engine.isPlayingFlow.value)
        assertEquals(songA.id, engine.currentSongFlow.value?.id)
    }

    @Test
    fun `removing last queue item clears currentSongFlow and playback state cleanly`() = runEngineTest {
        val songA = song("only")
        engine.playQueue(listOf(songA), 0)
        runCurrent()

        assertEquals(songA.id, engine.currentSongFlow.value?.id)
        engine.removeQueueItem(0)
        runCurrent()

        assertNull(engine.currentSongFlow.value)
        assertNull(engine.playerState.value.currentSong)
        assertFalse(engine.isPlayingFlow.value)
    }

    @Test
    fun `session restoration respects explicit MiniPlayer stop and restores once a new song is played`() {
        var restartedEngine: PlaybackEngine? = null
        runEngineTest({ restartedEngine }) {
            val songA = song("a")
            val songB = song("b")

            engine.playSong(songA)
            runCurrent()
            engine.stopIfSessionMatches(engine.playbackSessionGeneration.value)
            runCurrent()

            assertTrue("Explicit dismiss must persist wasExplicitlyStopped=true", explicitlyStoppedFlow.value)
            coVerify(atLeast = 1) { queueSnapshotDao.clearQueue() }

            // Playing Song B clears wasExplicitlyStopped back to false
            engine.playSong(songB)
            runCurrent()
            assertFalse("New song playback must clear wasExplicitlyStopped", explicitlyStoppedFlow.value)

            engine.release()
            runCurrent()

            // Simulate app restart: QueueSnapshotDao returns Song B
            coEvery { queueSnapshotDao.getSnapshotItems() } returns listOf(QueueSnapshotEntity("b", 0, isCurrent = true))
            coEvery { queueSnapshotDao.getPersistedQueue() } returns listOf(songEntity("b"))

            val restored = buildEngine(queueDao = queueSnapshotDao, lastPosMs = 15_000L)
            restartedEngine = restored
            runCurrent()

            assertNotNull(restored.currentSongFlow.value)
            assertEquals("b", restored.currentSongFlow.value?.id)
            assertEquals(15_000L, restored.playerState.value.currentPositionMs)
            assertFalse(restored.isPlayingFlow.value)
            assertEquals(PlaybackIntent.USER_PAUSED, restored.getPlaybackIntent())
        }
    }
}
