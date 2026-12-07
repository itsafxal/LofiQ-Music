package com.lofiq.playback.engine

import android.content.Context
import android.net.Uri
import android.os.Environment
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.lofiq.core.common.ConnectivityEvaluator
import com.lofiq.core.common.ConnectivityState
import com.lofiq.core.common.DispatcherProvider
import com.lofiq.core.common.NetworkConnectivityStatus
import com.lofiq.core.common.NetworkErrorClassifier
import com.lofiq.core.common.NetworkQualityMonitor
import com.lofiq.core.common.NetworkTransportType
import com.lofiq.core.database.dao.QueueSnapshotDao
import com.lofiq.core.datastore.LofiQPreferences
import com.lofiq.core.model.AudioQuality
import com.lofiq.core.model.PlaybackIntent
import com.lofiq.core.model.Song
import com.lofiq.resolver.core.ProviderAttemptSummary
import com.lofiq.resolver.core.ResolveRequest
import com.lofiq.resolver.core.ResolutionResult
import com.lofiq.resolver.core.ResolverException
import com.lofiq.resolver.core.ResolverOutcome
import com.lofiq.resolver.manager.ResolverManager
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.net.UnknownHostException
import java.nio.file.Files

@OptIn(ExperimentalCoroutinesApi::class)
class PlaybackOfflineRecoveryTest {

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
    private lateinit var connectivityFlow: MutableStateFlow<ConnectivityState>

    private fun createEngine(): PlaybackEngine {
        val prefs = mockk<LofiQPreferences>(relaxed = true) {
            every { crossfadeDurationSec } returns emptyFlow()
            every { wifiAudioQuality } returns emptyFlow()
            every { mobileAudioQuality } returns emptyFlow()
            every { repeatMode } returns emptyFlow()
            every { shuffleEnabled } returns emptyFlow()
        }
        val queueDao = mockk<QueueSnapshotDao>(relaxed = true) {
            coEvery { getPersistedQueue() } returns emptyList()
        }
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
            audioEffectsController = mockk(relaxed = true)
        )
    }

    @Before
    fun setup() {
        Dispatchers.setMain(testDispatcher)
        tempDir = Files.createTempDirectory("lofiq_playback_offline_test").toFile()
        mockkStatic(Uri::class)
        every { Uri.parse(any()) } returns mockk(relaxed = true)
        every { Uri.fromFile(any()) } returns mockk(relaxed = true)
        mockkStatic(Environment::class)
        every { Environment.getExternalStoragePublicDirectory(any()) } returns tempDir

        slotA = mockk(relaxed = true) {
            every { playbackState } returns Player.STATE_READY
            every { isPlaying } returns false
            every { currentPosition } returns 0L
        }
        slotB = mockk(relaxed = true) {
            every { playbackState } returns Player.STATE_IDLE
            every { isPlaying } returns false
            every { currentPosition } returns 0L
        }
        connectivityFlow = MutableStateFlow(ConnectivityState(status = NetworkConnectivityStatus.ONLINE))
        networkMonitor = mockk(relaxed = true) {
            every { connectivityState } returns connectivityFlow
            every { connectivityToken() } answers { connectivityFlow.value.status.name }
            every { checkOnlineOrNull() } answers { connectivityFlow.value.isOnlineAndValidated }
            every { isOnlineNow() } answers { connectivityFlow.value.isOnlineAndValidated }
            every { getEffectiveQuality(any()) } answers { firstArg() }
        }
        resolverManager = mockk(relaxed = true)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        unmockkStatic(Uri::class)
        unmockkStatic(Environment::class)
        tempDir.deleteRecursively()
    }

    @Test
    fun `selecting online song while offline shows prompt and preserves active local playback`() = runTest(testDispatcher) {
        val localFile = File(tempDir, "local_track.m4a").apply {
            writeBytes(ByteArray(20_000) { 2 })
        }
        val offlineSong = Song(
            id = "local_1",
            title = "Offline Song",
            artist = "Local Artist",
            sourceUrl = localFile.absolutePath,
            providerId = "local_download"
        )
        val onlineSong = Song(
            id = "yt_online_1",
            title = "Online Only Song",
            artist = "Remote Artist",
            providerId = "youtube",
            quality = AudioQuality.HIGH
        )

        val engine = createEngine()
        engine.playSong(offlineSong)
        runCurrent()
        assertEquals("local_1", engine.currentSongFlow.value?.id)
        assertNull(engine.offlineActionPrompt.value)

        // Go offline and tap an online-only track
        connectivityFlow.value = ConnectivityState(status = NetworkConnectivityStatus.OFFLINE)
        runCurrent()

        engine.playSong(onlineSong)
        runCurrent()

        // Active offline track must remain uninterrupted while offline prompt is surfaced
        assertEquals("local_1", engine.currentSongFlow.value?.id)
        assertNotNull(engine.offlineActionPrompt.value)
        assertEquals("yt_online_1", engine.offlineActionPrompt.value?.song?.id)
        coVerify(exactly = 0) { resolverManager.resolve(match<ResolveRequest> { it.songId == "yt_online_1" }) }
        engine.release()
    }

    @Test
    fun `recovery policy honors playbackIntent and prevents resume after user pause or stop`() {
        val song = Song(id = "yt_rec_1", title = "Stream Track", artist = "Artist")
        val pending = PendingPlaybackRecovery(
            song = song,
            resumePositionMs = 42_000L,
            sessionGeneration = 5L,
            retryAttempt = 0
        )

        assertTrue(
            PlaybackNetworkRecoveryPolicy.shouldEnterWaitingForNetwork(
                isTrackPlayableOffline = false,
                isOnlineValidated = false,
                playbackIntent = PlaybackIntent.PLAY,
                error = UnknownHostException("offline")
            )
        )
        assertFalse(
            PlaybackNetworkRecoveryPolicy.shouldEnterWaitingForNetwork(
                isTrackPlayableOffline = true,
                isOnlineValidated = false,
                playbackIntent = PlaybackIntent.PLAY,
                error = UnknownHostException("offline")
            )
        )

        // Recover when user still intends PLAY and generation matches
        assertTrue(
            PlaybackNetworkRecoveryPolicy.shouldAutoRecover(
                pending = pending,
                currentIntent = PlaybackIntent.PLAY,
                currentSongId = "yt_rec_1",
                currentSessionGeneration = 5L,
                isOnlineValidated = true,
                isCurrentlyPlaying = false
            )
        )

        // Never auto-play if user paused or stopped or switched tracks
        assertFalse(
            PlaybackNetworkRecoveryPolicy.shouldAutoRecover(
                pending = pending,
                currentIntent = PlaybackIntent.USER_PAUSED,
                currentSongId = "yt_rec_1",
                currentSessionGeneration = 5L,
                isOnlineValidated = true,
                isCurrentlyPlaying = false
            )
        )
        assertFalse(
            PlaybackNetworkRecoveryPolicy.shouldAutoRecover(
                pending = pending,
                currentIntent = PlaybackIntent.USER_STOPPED,
                currentSongId = "yt_rec_1",
                currentSessionGeneration = 5L,
                isOnlineValidated = true,
                isCurrentlyPlaying = false
            )
        )
        assertFalse(
            PlaybackNetworkRecoveryPolicy.shouldAutoRecover(
                pending = pending,
                currentIntent = PlaybackIntent.PLAY,
                currentSongId = "other_song",
                currentSessionGeneration = 6L,
                isOnlineValidated = true,
                isCurrentlyPlaying = false
            )
        )
    }

    @Test
    fun `network drop during online resolution waits non-destructively and resumes on validated restore`() = runTest(testDispatcher) {
        val song = Song(id = "yt_stream_1", title = "Lofi Chill", artist = "Streamer", providerId = "youtube")
        var shouldFailResolve = true
        coEvery { resolverManager.resolve(any()) } answers {
            if (shouldFailResolve) {
                throw UnknownHostException("No internet connection")
            }
            ResolutionResult(
                songId = song.id,
                streamUrl = "https://cdn.lofiq.test/${song.id}.m4a",
                mimeType = "audio/mp4",
                bitrateKbps = 256,
                providerId = "youtube"
            )
        }

        val engine = createEngine()
        engine.playSong(song)
        runCurrent()

        // Drop occurs right as resolve executes
        connectivityFlow.value = ConnectivityState(status = NetworkConnectivityStatus.OFFLINE)
        runCurrent()

        assertTrue(engine.isWaitingForNetworkFlow.value)
        assertFalse(engine.isBufferingFlow.value)
        assertEquals("yt_stream_1", engine.currentSongFlow.value?.id)
        assertEquals(PlaybackIntent.PLAY, engine.getPlaybackIntent())

        // Restore validated connectivity -> PlaybackEngine auto-resolves & clears waiting state
        shouldFailResolve = false
        connectivityFlow.value = ConnectivityState(status = NetworkConnectivityStatus.RECONNECTED)
        runCurrent()

        assertFalse(engine.isWaitingForNetworkFlow.value)
        coVerify(atLeast = 2) { resolverManager.resolve(match { it.songId == "yt_stream_1" }) }
        engine.release()
    }

    @Test
    fun `AllProvidersFailed caused by network outage never surfaces generic song unavailable error`() = runTest(testDispatcher) {
        val engine = createEngine()
        val networkFailedException = ResolverException.AllProvidersFailed(
            songId = "yt_net_1",
            attempts = listOf(
                ProviderAttemptSummary(
                    providerId = "youtube",
                    outcome = ResolverOutcome.NETWORK_ERROR,
                    reason = "Unable to resolve host",
                    latencyMs = 120L
                )
            )
        )
        assertTrue(NetworkErrorClassifier.isLikelyNetworkFailure(networkFailedException))
        val offlineMsg = engine.classifyPlaybackErrorMessage(networkFailedException, isOnlineValidated = false)
        assertTrue(offlineMsg.contains("No internet connection", ignoreCase = true))
        assertTrue(offlineMsg.contains("offline", ignoreCase = true))
        assertFalse(offlineMsg.contains("currently unavailable", ignoreCase = true))

        val onlineNetworkMsg = engine.classifyPlaybackErrorMessage(networkFailedException, isOnlineValidated = true)
        assertTrue(onlineNetworkMsg.contains("Network connection", ignoreCase = true))
        assertFalse(onlineNetworkMsg.contains("currently unavailable", ignoreCase = true))

        val genuinelyUnavailable = ResolverException.AllProvidersFailed(
            songId = "yt_missing_1",
            attempts = listOf(
                ProviderAttemptSummary(
                    providerId = "youtube",
                    outcome = ResolverOutcome.TRACK_NOT_FOUND,
                    reason = "Video removed",
                    latencyMs = 80L
                )
            )
        )
        assertEquals(
            "This song is currently unavailable.",
            engine.classifyPlaybackErrorMessage(genuinelyUnavailable, isOnlineValidated = true)
        )
        engine.release()
    }

    @Test
    fun `manual pause while offline prevents automatic playback resume on Back Online reconnect`() = runTest(testDispatcher) {
        val song = Song(id = "yt_stream_pause", title = "Paused Offline", artist = "Artist", providerId = "youtube")
        coEvery { resolverManager.resolve(any()) } throws UnknownHostException("offline")

        val engine = createEngine()
        engine.playSong(song)
        runCurrent()

        connectivityFlow.value = ConnectivityState(status = NetworkConnectivityStatus.OFFLINE)
        runCurrent()
        assertTrue(engine.isWaitingForNetworkFlow.value)

        // User explicitly pauses while offline -> clears pending recovery & sets USER_PAUSED
        engine.pause()
        runCurrent()
        assertEquals(PlaybackIntent.USER_PAUSED, engine.getPlaybackIntent())
        assertFalse(engine.isWaitingForNetworkFlow.value)
        assertFalse(engine.isBufferingFlow.value)

        // Restoring connectivity must NOT auto-resume playback
        coEvery { resolverManager.resolve(any()) } returns ResolutionResult(
            songId = song.id,
            streamUrl = "https://cdn.lofiq.test/${song.id}.m4a",
            mimeType = "audio/mp4",
            bitrateKbps = 256,
            providerId = "youtube"
        )
        connectivityFlow.value = ConnectivityState(status = NetworkConnectivityStatus.RECONNECTED)
        runCurrent()

        assertEquals(PlaybackIntent.USER_PAUSED, engine.getPlaybackIntent())
        coVerify(exactly = 1) { resolverManager.resolve(match { it.songId == "yt_stream_pause" }) }
        engine.release()
    }

    @Test
    fun `ConnectivityEvaluator classifies unvalidated Wi-Fi, Mobile Data handover, and full offline accurately`() {
        val mobileHandover = ConnectivityEvaluator.evaluate(
            ConnectivityEvaluator.RawCapabilities(
                hasActiveNetwork = true,
                hasInternetCapability = true,
                isValidated = true,
                isWifiOrEthernet = false,
                isCellular = true
            )
        )
        assertEquals(NetworkConnectivityStatus.ONLINE, mobileHandover.status)
        assertEquals(NetworkTransportType.MOBILE_DATA, mobileHandover.transport)
        assertTrue(mobileHandover.isOnlineAndValidated)

        val unvalidatedPortal = ConnectivityEvaluator.evaluate(
            ConnectivityEvaluator.RawCapabilities(
                hasActiveNetwork = true,
                hasInternetCapability = true,
                isValidated = false,
                isWifiOrEthernet = true
            )
        )
        assertEquals(NetworkConnectivityStatus.LIMITED_UNVALIDATED, unvalidatedPortal.status)
        assertTrue(unvalidatedPortal.isEffectivelyOffline)
        assertFalse(unvalidatedPortal.isOnlineAndValidated)

        val fullOffline = ConnectivityEvaluator.evaluate(
            ConnectivityEvaluator.RawCapabilities(
                hasActiveNetwork = false,
                hasInternetCapability = false,
                isValidated = false
            )
        )
        assertEquals(NetworkConnectivityStatus.OFFLINE, fullOffline.status)
        assertEquals(NetworkTransportType.NONE, fullOffline.transport)
        assertTrue(fullOffline.isEffectivelyOffline)
    }
}
