package com.lofiq.playback.engine

import android.content.Context
import android.net.Uri
import android.os.Environment
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import com.lofiq.core.common.AudioRoutingManager
import com.lofiq.core.common.BoundedNetworkRetryPolicy
import com.lofiq.core.common.DispatcherProvider
import com.lofiq.core.common.NetworkQualityMonitor
import com.lofiq.core.datastore.LofiQPreferences
import com.lofiq.core.model.AudioQuality
import com.lofiq.core.model.PlaybackIntent
import com.lofiq.core.model.PlaybackRepeatMode
import com.lofiq.core.model.Song
import com.lofiq.data.search.SearchRankingEngine
import com.lofiq.resolver.cache.ResolutionCache
import com.lofiq.resolver.core.ResolveRequest
import com.lofiq.resolver.core.ResolutionResult
import com.lofiq.resolver.core.ResolverException
import com.lofiq.resolver.manager.ResolverManager
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

@OptIn(ExperimentalCoroutinesApi::class)
class Bug3YouTube403AndRecoveryLoopTest {

    private class FakeSlot {
        val listeners = mutableListOf<Player.Listener>()
        val items = mutableListOf<MediaItem>()
        var volume: Float = 1f
        var playWhenReady: Boolean = false
        var playbackState: Int = Player.STATE_IDLE
        var isPlaying: Boolean = false
        var positionMs: Long = 0L
        var durationMs: Long = 289_000L
        var repeatMode: Int = Player.REPEAT_MODE_OFF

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
        every { player.audioSessionId } returns 101
        every { player.addListener(any()) } answers { state.listeners.add(firstArg()) }
        every { player.removeListener(any()) } answers { state.listeners.remove(firstArg()) }
        every { player.volume } answers { state.volume }
        every { player.volume = any() } answers { state.volume = firstArg() }
        every { player.playWhenReady } answers { state.playWhenReady }
        every { player.playWhenReady = any() } answers {
            state.playWhenReady = firstArg()
            state.updateIsPlaying()
        }
        every { player.playbackState } answers { state.playbackState }
        every { player.isPlaying } answers { state.isPlaying }
        every { player.currentPosition } answers { state.positionMs }
        every { player.duration } answers { state.durationMs }
        every { player.bufferedPosition } returns 20_000L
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
            state.playbackState = Player.STATE_BUFFERING
            state.listeners.toList().forEach { it.onPlaybackStateChanged(Player.STATE_BUFFERING) }
        }
        every { player.play() } answers {
            state.playWhenReady = true
            state.updateIsPlaying()
        }
        every { player.stop() } answers {
            state.playWhenReady = false
            state.playbackState = Player.STATE_IDLE
            state.updateIsPlaying()
        }
        every { player.clearMediaItems() } answers { state.items.clear() }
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
    private var engine: PlaybackEngine? = null

    private fun createEngine(): PlaybackEngine {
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
        every { nqm.connectivityToken() } returns "ONLINE"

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
            resolutionCache = mockk<ResolutionCache>(relaxed = true),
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
        tempDir = Files.createTempDirectory("lofiq_bug3_test").toFile()
        mockkStatic(Uri::class)
        every { Uri.parse(any()) } returns mockk(relaxed = true)
        mockkStatic(Environment::class)
        every { Environment.getExternalStoragePublicDirectory(any()) } returns tempDir

        slotA = FakeSlot()
        slotB = FakeSlot()
        resolverManager = mockk(relaxed = true)
    }

    @After
    fun tearDown() {
        runCatching { engine?.release() }
        unmockkStatic(Uri::class)
        unmockkStatic(Environment::class)
        tempDir.deleteRecursively()
    }

    private fun runEngineTest(block: suspend TestScope.(PlaybackEngine) -> Unit) = runTest(testDispatcher) {
        val created = createEngine().also { engine = it }
        try {
            block(created)
        } finally {
            created.release()
            runCurrent()
        }
    }

    @Test
    fun `online ExoPlayer 403 on YouTube immediately switches to JioSaavn instead of Waiting for connection loop`() = runEngineTest { engine ->
        val song = Song(
            id = "FO9rBogdRRQ",
            title = "Channa Mereya",
            artist = "Arijit Singh",
            durationSeconds = 289L,
            providerId = "youtube"
        )
        val observedHints = mutableListOf<String?>()
        coEvery { resolverManager.resolve(any()) } answers {
            val req = firstArg<ResolveRequest>()
            observedHints += req.providerHint
            if (req.providerHint == "jiosaavn") {
                ResolutionResult(
                    songId = song.id,
                    streamUrl = "https://aac.saavncdn.com/test_channa.mp4",
                    mimeType = "audio/mp4",
                    bitrateKbps = 320,
                    providerId = "jiosaavn"
                )
            } else {
                ResolutionResult(
                    songId = song.id,
                    streamUrl = "https://rr3---sn.googlevideo.com/videoplayback?c=IOS",
                    mimeType = "audio/mp4",
                    bitrateKbps = 130,
                    providerId = "youtube"
                )
            }
        }

        engine.playSong(song)
        runCurrent()

        // First resolve used youtube
        assertEquals(listOf("youtube"), observedHints)
        assertFalse(engine.isWaitingForNetworkFlow.value)

        // Simulate ExoPlayer hitting 403 Forbidden from googlevideo.com
        val http403 = HttpDataSource.InvalidResponseCodeException(
            403,
            "Forbidden",
            null,
            emptyMap(),
            DataSpec(mockk(relaxed = true)),
            ByteArray(0)
        )
        val playbackError = PlaybackException(
            "Source error",
            http403,
            PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS
        )
        slotA.listeners.toList().forEach { it.onPlayerError(playbackError) }
        runCurrent()

        // Must immediately fall back to JioSaavn WITHOUT entering Waiting for connection
        assertEquals(listOf("youtube", "jiosaavn"), observedHints)
        assertFalse(engine.isWaitingForNetworkFlow.value)
        assertEquals("jiosaavn", engine.playerState.value.activeProviderId)

        // Simulate JioSaavn stream becoming READY
        slotA.playbackState = Player.STATE_READY
        slotA.updateIsPlaying()
        slotA.listeners.toList().forEach { it.onPlaybackStateChanged(Player.STATE_READY) }
        runCurrent()
        assertTrue(engine.isPlayingFlow.value)
    }

    @Test
    fun `bounded online waiting retries increment attempt and terminate instead of looping forever`() = runEngineTest { engine ->
        val song = Song(
            id = "yt_only_broken",
            title = "Broken Track",
            artist = "Unknown Artist",
            durationSeconds = 200L,
            providerId = "youtube"
        )
        var resolveCalls = 0
        coEvery { resolverManager.resolve(any()) } answers {
            resolveCalls++
            throw ResolverException.NetworkError(
                message = "Timed out",
                cause = java.net.SocketTimeoutException("Timed out")
            )
        }

        engine.playSong(song)
        runCurrent()
        assertTrue(engine.isWaitingForNetworkFlow.value)

        // Advance past all bounded exponential retries (1.2s + 2.4s + 4.8s + 9.6s + 16s margin)
        repeat(6) {
            advanceTimeBy(BoundedNetworkRetryPolicy.DEFAULT_MAX_DELAY_MS + 1_000L)
            runCurrent()
        }

        // Must have stopped after bounded retries: 1 initial + DEFAULT_MAX_ATTEMPTS retries = 5 total
        assertEquals(BoundedNetworkRetryPolicy.DEFAULT_MAX_ATTEMPTS + 1, resolveCalls)
        assertFalse(engine.isWaitingForNetworkFlow.value)
        assertEquals(PlaybackIntent.USER_PAUSED, engine.getPlaybackIntent())
    }

    @Test
    fun `SearchRankingEngine prefers JioSaavn over YouTube when canonical track signatures match`() {
        val ytTrack = Song(
            id = "FO9rBogdRRQ",
            title = "Channa Mereya",
            artist = "Arijit Singh",
            durationSeconds = 289L,
            providerId = "youtube",
            artworkUrl = "https://i.ytimg.com/vi/FO9rBogdRRQ/hqdefault.jpg"
        )
        val saavnExact = Song(
            id = "uiEWT3kP",
            title = "Channa Mereya",
            artist = "Arijit Singh",
            album = "Ae Dil Hai Mushkil",
            durationSeconds = 289L,
            providerId = "jiosaavn",
            artworkUrl = "https://c.saavncdn.com/test/500x500.jpg"
        )
        val saavnCompositeArtist = saavnExact.copy(artist = "Pritam, Arijit Singh")

        val dedupedRanked = SearchRankingEngine.rankAndDeduplicateSongs(
            query = "Channa Mereya Arijit Singh",
            candidates = listOf(saavnExact, ytTrack),
            limit = 10
        )
        assertEquals(1, dedupedRanked.size)
        assertEquals("jiosaavn", dedupedRanked.first().providerId)
        assertEquals("uiEWT3kP", dedupedRanked.first().id)

        val compositeRanked = SearchRankingEngine.rankAndDeduplicateSongs(
            query = "Channa Mereya Arijit Singh",
            candidates = listOf(saavnCompositeArtist, ytTrack),
            limit = 10
        )
        assertEquals("jiosaavn", compositeRanked.first().providerId)
    }

    @Test
    fun `mid-stream READY at retry position does NOT reset retry counter into infinite 403 loop`() = runEngineTest { engine ->
        val song = Song(
            id = "EjlLdjzE7dg",
            title = "Real Life",
            artist = "The Weeknd",
            durationSeconds = 224L,
            providerId = "youtube"
        )
        val observedRequests = mutableListOf<ResolveRequest>()
        coEvery { resolverManager.resolve(any()) } answers {
            val req = firstArg<ResolveRequest>()
            observedRequests += req
            ResolutionResult(
                songId = song.id,
                streamUrl = "https://rr1---sn.googlevideo.com/videoplayback?c=IOS",
                mimeType = "audio/webm",
                bitrateKbps = 145,
                providerId = "youtube"
            )
        }

        engine.playSong(song)
        runCurrent()

        slotA.positionMs = 54_193L
        slotA.playbackState = Player.STATE_READY
        slotA.updateIsPlaying()
        slotA.listeners.toList().forEach { it.onPlaybackStateChanged(Player.STATE_READY) }
        runCurrent()

        val http403 = HttpDataSource.InvalidResponseCodeException(
            403,
            "Forbidden",
            null,
            emptyMap(),
            DataSpec(mockk(relaxed = true)),
            ByteArray(0)
        )
        val playbackError = PlaybackException(
            "Source error",
            http403,
            PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS
        )

        // Fire 3 consecutive mid-stream 403 errors where ExoPlayer briefly emits STATE_READY at 54193ms without advancing
        repeat(3) {
            slotA.positionMs = 54_193L
            slotA.listeners.toList().forEach { it.onPlayerError(playbackError) }
            runCurrent()
            slotA.playbackState = Player.STATE_READY
            slotA.updateIsPlaying()
            slotA.listeners.toList().forEach { it.onPlaybackStateChanged(Player.STATE_READY) }
            runCurrent()
        }

        // First retry sets forceYouTubePoToken=true (after initial resolve), and total resolves stay strictly bounded (<= 3, NOT infinite)
        assertTrue(observedRequests.size <= 3)
        assertTrue(observedRequests.drop(1).all { it.forceYouTubePoToken })
    }

    @Test
    fun `exhausted HTTP 403 when internet is online does NOT enter infinite waitingForNetwork loop`() = runEngineTest { engine ->
        val ytOnlySong = Song(
            id = "jqfT7nZFZ3I",
            title = "Rainy Night Train",
            artist = "Zyra Music",
            durationSeconds = 3600L,
            providerId = "youtube"
        )
        var resolveCount = 0
        coEvery { resolverManager.resolve(any()) } answers {
            resolveCount++
            ResolutionResult(
                songId = ytOnlySong.id,
                streamUrl = "https://rr2---sn-5np5oxu-ug86.googlevideo.com/videoplayback?c=ANDROID_VR",
                mimeType = "audio/webm",
                bitrateKbps = 174,
                providerId = "youtube"
            )
        }

        engine.playSong(ytOnlySong)
        runCurrent()

        slotA.playbackState = Player.STATE_READY
        slotA.updateIsPlaying()
        slotA.listeners.toList().forEach { it.onPlaybackStateChanged(Player.STATE_READY) }
        runCurrent()

        val http403 = HttpDataSource.InvalidResponseCodeException(
            403,
            "Forbidden",
            null,
            emptyMap(),
            DataSpec(mockk(relaxed = true)),
            ByteArray(0)
        )
        val playbackError = PlaybackException(
            "Source error",
            http403,
            PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS
        )

        repeat(3) {
            slotA.positionMs = 49_113L
            slotA.listeners.toList().forEach { it.onPlayerError(playbackError) }
            runCurrent()
        }

        assertFalse(
            "Online HTTP 403 after stream retries exhausted must never trap user in waitingForNetwork loop",
            engine.isWaitingForNetworkFlow.value
        )
        assertTrue("Resolve calls stay capped at <= 3 instead of looping through network waits", resolveCount <= 3)
    }
}
