package com.lofiq.fix30

import android.content.Context
import android.database.sqlite.SQLiteConstraintException
import android.database.sqlite.SQLiteDatabaseLockedException
import android.media.AudioManager
import android.net.Uri
import android.os.Environment
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.lofiq.core.common.AudioRoutingManager
import com.lofiq.core.common.ConnectivityState
import com.lofiq.core.common.DispatcherProvider
import com.lofiq.core.common.NetworkConnectivityStatus
import com.lofiq.core.common.NetworkQualityMonitor
import com.lofiq.core.common.NetworkTransportType
import com.lofiq.core.database.dao.FavoriteDao
import com.lofiq.core.database.dao.PlaybackHistoryDao
import com.lofiq.core.database.dao.QueueSnapshotDao
import com.lofiq.core.database.dao.SongDao
import com.lofiq.core.database.entities.SongEntity
import com.lofiq.core.database.safety.DatabaseFailureClassifier
import com.lofiq.core.database.safety.DatabaseHealthStatus
import com.lofiq.core.database.safety.DatabaseHealthTracker
import com.lofiq.core.datastore.LofiQPreferences
import com.lofiq.core.model.Artist
import com.lofiq.core.model.AudioQuality
import com.lofiq.core.model.PlaybackIntent
import com.lofiq.core.model.PlaybackRepeatMode
import com.lofiq.core.model.QueueSourceType
import com.lofiq.core.model.Song
import androidx.compose.ui.unit.dp
import com.lofiq.ui.components.BUFFERING_BLUR_RADIUS_DP
import com.lofiq.ui.components.BufferingOverlayController
import com.lofiq.ui.components.BufferingPresentationPhase
import com.lofiq.ui.components.RHYTHM_PULSE_DEBOUNCE_MS
import com.lofiq.ui.components.RHYTHM_PULSE_IDLE_RESTORE_MS
import com.lofiq.ui.components.computeBufferingBlurTargetDp
import com.lofiq.ui.components.computePulseWaveGeometry
import com.lofiq.ui.components.computeRhythmPulseDimensions
import com.lofiq.ui.components.isPlaybackActivelyBuffering
import com.lofiq.data.artist.ArtistImageProvider
import com.lofiq.data.download.TrackDownloadManager
import com.lofiq.data.lyrics.matcher.LyricsIdentityMatcher
import com.lofiq.data.search.SearchRankingEngine
import com.lofiq.feature.home.computeCarouselOverlayTextAlpha
import com.lofiq.feature.home.computeRecentlyPlayedCarouselSpec
import com.lofiq.feature.home.discovery.DiscoveryShelfType
import com.lofiq.feature.home.discovery.MusicLanguage
import com.lofiq.feature.home.discovery.PersonalizedTasteProfile
import com.lofiq.feature.home.discovery.ShelfPaginationHelper
import com.lofiq.feature.player.resolveOverflowActionGroups
import com.lofiq.playback.engine.PlaybackEngine
import com.lofiq.resolver.cache.ResolutionCache
import com.lofiq.resolver.core.ResolveRequest
import com.lofiq.resolver.core.ResolutionResult
import com.lofiq.resolver.core.ResolverException
import com.lofiq.resolver.core.StreamValidator
import com.lofiq.resolver.core.TrackIdentityMatcher
import com.lofiq.resolver.manager.ResolverManager
import com.lofiq.resolver.prefetch.PrefetchManager
import com.lofiq.resolver.providers.ProviderAdapter
import com.lofiq.resolver.providers.ProviderCapabilities
import com.lofiq.resolver.providers.youtube.YouTubeMetadataProvider
import com.lofiq.resolver.providers.youtube.YouTubeStreamExtractor
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.lang.reflect.Proxy

@OptIn(ExperimentalCoroutinesApi::class)
class Fix30PersonalTestingRegressionTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun testDispatchers(dispatcher: CoroutineDispatcher) = object : DispatcherProvider {
        override val main: CoroutineDispatcher = dispatcher
        override val io: CoroutineDispatcher = dispatcher
        override val default: CoroutineDispatcher = dispatcher
        override val unconfined: CoroutineDispatcher = dispatcher
    }

    @Test
    fun `DatabaseHealthTracker ignores CancellationException and constraint races while recovering on reportHealthy`() {
        val tracker = DatabaseHealthTracker()

        tracker.reportFailure(CancellationException("Job cancelled during rapid skip"))
        assertEquals(DatabaseHealthStatus.HEALTHY, tracker.state.value.status)

        tracker.reportFailure(SQLiteConstraintException("UNIQUE constraint failed"))
        assertEquals(DatabaseHealthStatus.HEALTHY, tracker.state.value.status)

        tracker.reportFailure(RuntimeException("Unrelated non-storage error"))
        assertEquals(DatabaseHealthStatus.HEALTHY, tracker.state.value.status)

        tracker.reportFailure(SQLiteDatabaseLockedException("database is locked"))
        assertEquals(DatabaseHealthStatus.DATABASE_LOCKED, tracker.state.value.status)
        assertTrue(tracker.state.value.isDegraded)

        tracker.reportHealthy()
        assertEquals(DatabaseHealthStatus.HEALTHY, tracker.state.value.status)
        assertFalse(tracker.state.value.isDegraded)
        assertFalse(DatabaseFailureClassifier.isDatabaseOrStorageFailure(CancellationException("cancel")))
    }

    @Test
    fun `TrackIdentityMatcher matches Jeevana titles including From suffix variants`() {
        val eval = TrackIdentityMatcher.evaluate(
            requestedTitle = "Jeevana",
            requestedArtist = "KS Harisankar",
            requestedDurationSec = 259L,
            candidate = TrackIdentityMatcher.CandidateTrack(
                providerId = "jiosaavn",
                providerTrackId = "aOPU81BG",
                title = "Jeevana - From \"Jeevana\"",
                artist = "K S Harisankar, Swathy Manu, Vijin Cholakkal",
                album = "Jeevana",
                durationSeconds = 259L,
                channelName = "jiosaavn",
                language = "malayalam"
            ),
            requestedLanguage = "malayalam",
            requestedAlbum = "Jeevana"
        )
        assertTrue("Expected Jeevana From variant to match, got: ${eval.reason}", eval.isAccepted)
    }

    @Test
    fun `ResolverManager immediately falls back to JioSaavn when primary YouTube provider times out`() = runTest {
        val dispatchers = testDispatchers(StandardTestDispatcher(testScheduler))
        val cache = mockk<ResolutionCache>(relaxed = true)
        coEvery { cache.get(any()) } returns null
        val validator = mockk<StreamValidator>(relaxed = true)
        coEvery { validator.validateStream(any(), any()) } returns true

        var ytCalls = 0
        val ytProvider = object : ProviderAdapter {
            override val providerId: String = "youtube"
            override val displayName: String = "YouTube"
            override val capabilities = ProviderCapabilities()
            override suspend fun canHandle(request: ResolveRequest) = true
            override suspend fun resolve(request: ResolveRequest): ResolutionResult {
                ytCalls++
                throw ResolverException.Timeout(6_000L)
            }
            override suspend fun search(query: String, page: Int, limit: Int) = emptyList<Song>()
            override suspend fun getSongDetails(songId: String) = null
            override suspend fun getTrending(page: Int, limit: Int) = emptyList<Song>()
        }

        val saavnProvider = object : ProviderAdapter {
            override val providerId: String = "jiosaavn"
            override val displayName: String = "JioSaavn"
            override val capabilities = ProviderCapabilities()
            override suspend fun canHandle(request: ResolveRequest) = true
            override suspend fun resolve(request: ResolveRequest): ResolutionResult {
                return ResolutionResult(
                    songId = request.songId,
                    streamUrl = "https://aac.saavncdn.com/test_320.mp4",
                    bitrateKbps = 320,
                    quality = AudioQuality.HIGH,
                    providerId = "jiosaavn",
                    resolvedTitle = request.songTitle,
                    resolvedArtist = request.artistName
                )
            }
            override suspend fun search(query: String, page: Int, limit: Int) = emptyList<Song>()
            override suspend fun getSongDetails(songId: String) = null
            override suspend fun getTrending(page: Int, limit: Int) = emptyList<Song>()
        }

        val manager = ResolverManager(
            providers = setOf(ytProvider, saavnProvider),
            cache = cache,
            streamValidator = validator,
            dispatchers = dispatchers
        )

        val res = manager.resolve(
            ResolveRequest(
                songId = "yt_abc12345678",
                songTitle = "Jeevana",
                artistName = "K.S. Harisankar",
                providerHint = "youtube",
                allowFallback = true
            )
        )
        assertEquals(1, ytCalls)
        assertEquals("jiosaavn", res.providerId)
    }

    @Test
    fun `LyricsIdentityMatcher rejects incompatible script for explicit song language and accepts native script`() {
        val song = Song(
            id = "aOPU81BG",
            title = "Jeevana",
            artist = "K.S. Harisankar",
            album = "Jeevana",
            durationSeconds = 259L,
            providerId = "jiosaavn",
            language = "malayalam"
        )

        val tamilOnly = "இந்த இரவிலே நான் படுக்கும் போது மடியில் சாயும் நீயடி அந்த நினைப்பிலே நீ மாயும் போது தூங்க முடியல ஏனடி"
        val rejected = LyricsIdentityMatcher.evaluateCandidate(
            song = song,
            candidateTitle = "Jeevana",
            candidateArtist = "KS Harisankar",
            candidateDurationSec = 259L,
            candidateLyricsText = tamilOnly
        )
        assertFalse("Pure Tamil script must be rejected for explicit Malayalam song", rejected.isAccepted)

        val malayalamLines = "മഞ്ഞു മൂടും മന്ദാരം തെന്നൽ മൂളും കിന്നാരം ചാഞ്ചാടും മൗനരാഗം മെല്ലെ മെല്ലെ തൊട്ടുണർത്തും ആ സുഗന്ധം"
        val accepted = LyricsIdentityMatcher.evaluateCandidate(
            song = song,
            candidateTitle = "Jeevana",
            candidateArtist = "KS Harisankar",
            candidateDurationSec = 259L,
            candidateLyricsText = malayalamLines
        )
        assertTrue("Native Malayalam lyrics must be accepted", accepted.isAccepted)
    }

    @Test
    fun `YouTubeMetadataProvider normalizePlaylistBrowseId ensures VL prefix on RDCLAK and PL ids`() {
        val provider = YouTubeMetadataProvider(
            httpClient = OkHttpClient(),
            json = Json { ignoreUnknownKeys = true },
            dispatchers = testDispatchers(StandardTestDispatcher())
        )

        assertEquals(
            "VLRDCLAK5uy_nRO7M0CbEhyxDZlsCU9oX2nZS2Ei79-2U",
            provider.normalizePlaylistBrowseId("RDCLAK5uy_nRO7M0CbEhyxDZlsCU9oX2nZS2Ei79-2U")
        )
        assertEquals(
            "VLPLrfwUp2YzoKuWVN-KsoCBODn_omHdW4d9",
            provider.normalizePlaylistBrowseId("PLrfwUp2YzoKuWVN-KsoCBODn_omHdW4d9")
        )
        assertEquals(
            "VLPLrfwUp2YzoKuWVN-KsoCBODn_omHdW4d9",
            provider.normalizePlaylistBrowseId("yt_pl_VLPLrfwUp2YzoKuWVN-KsoCBODn_omHdW4d9")
        )
    }

    @Test
    fun `TrackDownloadManager deleteDownload updates storageStats and prevents reconcile resurrection even if file remains on storage`() = kotlinx.coroutines.runBlocking {
        val dlDispatcher = StandardTestDispatcher()
        val dispatchers = testDispatchers(dlDispatcher)
        val filesDir = tempFolder.newFolder("files")
        val extMusicDir = tempFolder.newFolder("ext_music")
        val fakePublicMusic = tempFolder.newFolder("pub_music")
        val metaDir = tempFolder.newFolder("dl_meta")
        val partialDir = tempFolder.newFolder("dl_part")

        val lofiqPubDir = File(fakePublicMusic, "LofiQ").apply { mkdirs() }
        val songFile = File(lofiqPubDir, "Test Track - Test Artist.m4a").apply {
            writeBytes(ByteArray(24_000) { 0x11 })
        }

        val initialEntity = SongEntity(
            id = "song_del_1",
            title = "Test Track",
            artist = "Test Artist",
            album = "Test Album",
            durationSeconds = 200L,
            artworkUrl = "",
            highResArtworkUrl = "",
            sourceUrl = songFile.absolutePath,
            providerId = "local_download",
            quality = "HIGH",
            addedAt = 1000L
        )
        val storedDownloads = MutableStateFlow(listOf(initialEntity))

        val context = mockk<Context>(relaxed = true)
        every { context.filesDir } returns filesDir
        every { context.cacheDir } returns tempFolder.newFolder("cache")
        every { context.getExternalFilesDir(Environment.DIRECTORY_MUSIC) } returns extMusicDir
        every { context.getExternalFilesDir(null) } returns extMusicDir

        val songDao = mockk<SongDao>(relaxed = true)
        coEvery { songDao.observeDownloads() } returns storedDownloads
        coEvery { songDao.getDownloadsSync() } answers { storedDownloads.value }
        coEvery { songDao.getById(any()) } answers { inv ->
            val id = inv.invocation.args[0] as String
            storedDownloads.value.firstOrNull { it.id == id }
        }
        coEvery { songDao.observeAll() } answers { flowOf(storedDownloads.value) }
        coEvery { songDao.isReferencedByUserCollections(any()) } returns false
        coEvery { songDao.deleteDownload(any()) } answers { inv ->
            val id = inv.invocation.args[0] as String
            storedDownloads.value = storedDownloads.value.filterNot { it.id == id }
        }
        coEvery { songDao.insertOrUpdateAll(any()) } answers { inv ->
            @Suppress("UNCHECKED_CAST")
            val added = inv.invocation.args[0] as List<SongEntity>
            storedDownloads.value = (storedDownloads.value + added).distinctBy { it.id }
        }

        val favoriteDao = mockk<FavoriteDao>(relaxed = true)
        coEvery { favoriteDao.isFavorite(any()) } returns false

        val prefs = mockk<LofiQPreferences>(relaxed = true)
        every { prefs.downloadQuality } returns flowOf(AudioQuality.HIGH)
        every { prefs.downloadWifiOnly } returns flowOf(false)
        every { prefs.downloadSafTreeUri } returns flowOf(null)
        every { prefs.downloadAutoResume } returns flowOf(true)

        val networkMonitor = mockk<NetworkQualityMonitor>(relaxed = true)
        every { networkMonitor.connectivityState } returns MutableStateFlow(
            ConnectivityState(
                status = NetworkConnectivityStatus.ONLINE,
                transport = NetworkTransportType.WIFI,
                isValidated = true
            )
        )
        every { networkMonitor.connectivityToken() } returns NetworkConnectivityStatus.ONLINE.name

        mockkStatic(Environment::class)
        every { Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC) } returns fakePublicMusic
        try {
            val mgr = TrackDownloadManager(
                context = context,
                resolverManager = mockk(relaxed = true),
                songDao = songDao,
                favoriteDao = favoriteDao,
                okHttpClient = OkHttpClient(),
                dispatchers = dispatchers,
                networkQualityMonitor = networkMonitor,
                notificationHelper = mockk(relaxed = true),
                databaseHealthTracker = DatabaseHealthTracker(),
                preferences = prefs
            )
            mgr.configureForTest(metaDir = metaDir, partialDir = partialDir, enableWorkManagerScheduling = false, enableMediaExtractorCheck = false)
            dlDispatcher.scheduler.runCurrent()
            dlDispatcher.scheduler.advanceTimeBy(100)
            dlDispatcher.scheduler.runCurrent()

            assertEquals(1, mgr.storageStats.value.count)

            mgr.deleteDownload("song_del_1")
            dlDispatcher.scheduler.runCurrent()
            dlDispatcher.scheduler.advanceTimeBy(100)
            dlDispatcher.scheduler.runCurrent()

            assertEquals(0, storedDownloads.value.size)
            assertEquals(0, mgr.storageStats.value.count)

            // Simulate orphaned public file surviving scoped-storage delete
            songFile.writeBytes(ByteArray(24_000) { 0x22 })
            val recJob = kotlinx.coroutines.CoroutineScope(dlDispatcher).launch {
                mgr.reconcileDownloadsSync()
            }
            var guard = 0
            while (!recJob.isCompleted && guard++ < 50) {
                dlDispatcher.scheduler.runCurrent()
                dlDispatcher.scheduler.advanceTimeBy(10)
            }
            dlDispatcher.scheduler.runCurrent()

            // Tombstone prevents deleted download resurrection
            assertEquals(0, storedDownloads.value.size)
            assertEquals(0, mgr.storageStats.value.count)
        } finally {
            unmockkStatic(Environment::class)
        }
    }

    @Test
    fun `PlaybackEngine rapid 3x next resolves only the final target song and classifies error causes clearly`() = runTest {
        val engDispatcher = StandardTestDispatcher()
        val dispatchers = testDispatchers(engDispatcher)
        val audioManager = mockk<AudioManager>(relaxed = true)
        every { audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS) } returns emptyArray()
        val context = mockk<Context>(relaxed = true)
        val tmpDir = tempFolder.newFolder("pb_ctx")
        every { context.filesDir } returns tmpDir
        every { context.getExternalFilesDir(any()) } returns tmpDir
        every { context.getSystemService(Context.AUDIO_SERVICE) } returns audioManager
        val mockPlayerA = createNoOpExoPlayer()
        val mockPlayerB = createNoOpExoPlayer()

        val resolverManager = mockk<ResolverManager>(relaxed = true)
        val resolvedTitles = mutableListOf<String>()
        coEvery { resolverManager.resolve(any()) } coAnswers {
            val req = firstArg<ResolveRequest>()
            resolvedTitles.add(req.songTitle)
            ResolutionResult(
                songId = req.songId,
                streamUrl = "https://cdn.example.com/${req.songId}.m4a",
                providerId = "jiosaavn"
            )
        }

        val prefs = mockk<LofiQPreferences>(relaxed = true)
        every { prefs.repeatMode } returns MutableStateFlow(PlaybackRepeatMode.OFF)
        every { prefs.shuffleEnabled } returns MutableStateFlow(false)
        every { prefs.crossfadeDurationSec } returns MutableStateFlow(0)
        every { prefs.audioQuality } returns MutableStateFlow(AudioQuality.HIGH)
        every { prefs.wifiAudioQuality } returns MutableStateFlow(AudioQuality.HIGH)
        every { prefs.mobileAudioQuality } returns MutableStateFlow(AudioQuality.STANDARD)
        every { prefs.smartAutoplayEnabled } returns MutableStateFlow(false)
        every { prefs.wasExplicitlyStopped } returns MutableStateFlow(true)
        every { prefs.lastPlayedPositionMs } returns MutableStateFlow(0L)

        val networkMonitor = mockk<NetworkQualityMonitor>(relaxed = true)
        every { networkMonitor.connectivityState } returns MutableStateFlow(
            ConnectivityState(
                status = NetworkConnectivityStatus.ONLINE,
                transport = NetworkTransportType.WIFI,
                isValidated = true
            )
        )
        every { networkMonitor.connectivityToken() } returns NetworkConnectivityStatus.ONLINE.name
        every { networkMonitor.getEffectiveQuality(any()) } returns AudioQuality.HIGH

        mockkStatic(Uri::class)
        every { Uri.parse(any()) } returns mockk(relaxed = true)
        mockkStatic(Environment::class)
        every { Environment.getExternalStoragePublicDirectory(any()) } returns tmpDir
        var engine: PlaybackEngine? = null
        try {
            engine = PlaybackEngine(
                context = context,
                playerSlotA = mockPlayerA,
                playerSlotB = mockPlayerB,
                resolverManager = resolverManager,
                resolutionCache = mockk<ResolutionCache>(relaxed = true),
                prefetchManager = mockk<PrefetchManager>(relaxed = true),
                historyDao = mockk<PlaybackHistoryDao>(relaxed = true),
                songDao = mockk<SongDao>(relaxed = true),
                favoriteDao = mockk<FavoriteDao>(relaxed = true),
                queueSnapshotDao = mockk<QueueSnapshotDao>(relaxed = true),
                preferences = prefs,
                networkQualityMonitor = networkMonitor,
                audioRoutingManager = AudioRoutingManager(context, mockPlayerA, mockPlayerB, dispatchers),
                audioEffectsController = mockk(relaxed = true),
                dispatchers = dispatchers
            )
            engDispatcher.scheduler.runCurrent()

            val queue = (0..4).map { idx ->
                Song(id = "s_$idx", title = "Song $idx", artist = "Artist", providerId = "jiosaavn")
            }
            engine.playQueue(queue, startIndex = 0, sourceType = QueueSourceType.PLAYLIST)
            engDispatcher.scheduler.runCurrent()
            engDispatcher.scheduler.advanceTimeBy(250)
            engDispatcher.scheduler.runCurrent()
            resolvedTitles.clear()

            // Rapid 3x Next burst before main looper advances intermediate resolutions
            engine.next()
            engine.next()
            engine.next()
            engDispatcher.scheduler.runCurrent()
            engDispatcher.scheduler.advanceTimeBy(300)
            engDispatcher.scheduler.runCurrent()

            assertEquals("s_3", engine.currentSong?.id)
            assertEquals(listOf("Song 3"), resolvedTitles)

            assertTrue(
                engine.classifyPlaybackErrorMessage(ResolverException.Timeout(15000L), true)
                    .contains("timed out", ignoreCase = true)
            )
            assertTrue(
                engine.classifyPlaybackErrorMessage(IOException("reset"), false)
                    .contains("offline", ignoreCase = true)
            )
            assertTrue(
                engine.classifyPlaybackErrorMessage(RuntimeException("HTTP 403 expire"), true)
                    .contains("expired", ignoreCase = true)
            )
        } finally {
            engine?.release()
            unmockkStatic(Environment::class)
            unmockkStatic(Uri::class)
        }
    }

    @Test
    fun `ArtistImageProvider and SearchRankingEngine reject Deezer empty-hash URLs and preserve valid portraits`() {
        assertFalse(ArtistImageProvider.isValidPortraitUrl(""))
        assertFalse(ArtistImageProvider.isValidPortraitUrl("https://cdn-images.dzcdn.net/images/artist//500x500-000000-80-0-0.jpg"))
        assertFalse(ArtistImageProvider.isValidPortraitUrl("https://static.saavncdn.com/_i/share-image-2.png"))
        assertFalse(ArtistImageProvider.isValidPortraitUrl("https://www.jiosaavn.com/_i/3.0/artist-default-music.png"))
        assertFalse(ArtistImageProvider.isValidPortraitUrl("https://i.ytimg.com/vi/abc123/hqdefault.jpg"))

        assertTrue(ArtistImageProvider.isValidPortraitUrl("https://cdn-images.dzcdn.net/images/artist/e03dadf32867ef746c362fc0d9235774/500x500-000000-80-0-0.jpg"))
        assertTrue(ArtistImageProvider.isValidPortraitUrl("https://c.saavncdn.com/artists/Vinayak_Sasikumar_003_20230810092138_500x500.jpg"))

        val ranked = SearchRankingEngine.rankAndDeduplicateArtists(
            query = "Vinayak Sasikumar",
            artists = listOf(
                Artist(
                    id = "dz_broken",
                    name = "Vinayak Sasikumar",
                    imageUrl = "https://cdn-images.dzcdn.net/images/artist//500x500-000000-80-0-0.jpg",
                    description = "Artist"
                ),
                Artist(
                    id = "js_valid",
                    name = "Vinayak Sasikumar",
                    imageUrl = "https://c.saavncdn.com/artists/Vinayak_Sasikumar_003_20230810092138_500x500.jpg",
                    description = "Artist"
                )
            ),
            limit = 5
        )
        assertEquals(1, ranked.size)
        assertEquals("https://c.saavncdn.com/artists/Vinayak_Sasikumar_003_20230810092138_500x500.jpg", ranked.first().imageUrl)
    }

    @Test
    fun `ShelfPaginationHelper expands artist and theme shelves indefinitely without loops or BGM contamination`() {
        val existing = (1..20).map { i ->
            Song(
                id = "ani_$i",
                title = "Anirudh Track $i",
                artist = "Anirudh Ravichander",
                durationSeconds = 210,
                language = "Tamil"
            )
        }
        val incoming = listOf(
            Song(id = "ani_20", title = "Anirudh Track 20", artist = "Anirudh Ravichander", durationSeconds = 210, language = "Tamil"),
            Song(id = "ani_21", title = "Anirudh Track 21", artist = "Anirudh Ravichander", durationSeconds = 225, language = "Tamil"),
            Song(id = "ani_22", title = "Anirudh Track 22", artist = "Anirudh Ravichander, Jonita Gandhi", durationSeconds = 200, language = "Tamil"),
            Song(id = "ani_bgm", title = "Anirudh Original BGM Theme Score", artist = "Anirudh Ravichander", durationSeconds = 110, language = "Tamil"),
            Song(id = "ani_karaoke", title = "Anirudh Track 21 Karaoke", artist = "Anirudh Ravichander", durationSeconds = 210, language = "Tamil"),
            Song(id = "other_artist", title = "Completely Unrelated Song", artist = "Random DJ", durationSeconds = 195, language = "Hindi")
        )

        val filtered = ShelfPaginationHelper.filterAppendedCandidates(
            candidates = incoming,
            alreadyPresentSongs = existing,
            profile = PersonalizedTasteProfile(),
            dislikedSongIds = emptySet(),
            targetLanguage = MusicLanguage.TAMIL,
            artistFocus = "Anirudh Ravichander"
        )
        assertEquals(listOf("ani_21", "ani_22"), filtered.map { it.id })

        val variants = ShelfPaginationHelper.buildQueryVariants(
            baseQuery = "Anirudh Ravichander hit songs official audio",
            type = DiscoveryShelfType.ARTIST_SPOTLIGHT,
            artistFocus = "Anirudh Ravichander",
            language = MusicLanguage.TAMIL,
            moodTag = null
        )
        assertTrue(variants.size >= 4)
        assertEquals(variants.distinct().size, variants.size)
    }

    @Test
    fun `PlayerOverflowMenu action groups terminate cleanly on Listen Together without trailing bloat`() {
        val groups = resolveOverflowActionGroups(hasAlbumAction = true, hasSyncManager = true)
        assertTrue(groups.isNotEmpty())
        val allIds = groups.flatten()
        assertTrue(allIds.isNotEmpty())
        assertEquals("LISTEN_TOGETHER", allIds.last().name)
    }

    @Test
    fun `RhythmPulse buffering state obeys 300-400ms threshold, pulse geometry, and suppression rules`() {
        assertTrue(RHYTHM_PULSE_DEBOUNCE_MS in 300L..400L)

        assertTrue(
            isPlaybackActivelyBuffering(
                isPlayerBuffering = true,
                playbackIntent = PlaybackIntent.PLAY,
                isWaitingForNetwork = false
            )
        )
        assertFalse(
            isPlaybackActivelyBuffering(
                isPlayerBuffering = true,
                playbackIntent = PlaybackIntent.USER_PAUSED,
                isWaitingForNetwork = false
            )
        )
        assertFalse(
            isPlaybackActivelyBuffering(
                isPlayerBuffering = true,
                playbackIntent = PlaybackIntent.USER_STOPPED,
                isWaitingForNetwork = false
            )
        )
        assertFalse(
            isPlaybackActivelyBuffering(
                isPlayerBuffering = true,
                playbackIntent = PlaybackIntent.PLAY,
                isWaitingForNetwork = true
            )
        )

        val (startRadius, startAlpha) = computePulseWaveGeometry(0f)
        val (midRadius, midAlpha) = computePulseWaveGeometry(0.5f)
        val (endRadius, endAlpha) = computePulseWaveGeometry(1f)
        assertTrue(startRadius < midRadius && midRadius < endRadius)
        assertTrue(startAlpha > midAlpha && midAlpha > endAlpha)
        assertEquals(0f, endAlpha, 0.0001f)
    }

    @Test
    fun `Centered RhythmPulse sizing stays within 48-56dp icon and 110-130dp pulse area with safe blur gating`() {
        val compact = computeRhythmPulseDimensions(smallestScreenWidthDp = 320)
        val standard = computeRhythmPulseDimensions(smallestScreenWidthDp = 390)
        val large = computeRhythmPulseDimensions(smallestScreenWidthDp = 720)

        for (dims in listOf(compact, standard, large)) {
            assertTrue(dims.iconSizeDp in 48.dp..56.dp)
            assertTrue(dims.pulseAreaDp in 110.dp..130.dp)
            assertTrue(dims.orbSizeDp > dims.iconSizeDp)
            assertTrue(dims.pulseAreaDp > dims.orbSizeDp)
        }
        assertTrue(compact.iconSizeDp <= standard.iconSizeDp && standard.iconSizeDp <= large.iconSizeDp)

        assertEquals(
            BUFFERING_BLUR_RADIUS_DP.dp,
            computeBufferingBlurTargetDp(
                isBuffering = true,
                supportsRenderEffectBlur = true,
                reduceMotion = false
            )
        )
        assertEquals(
            0.dp,
            computeBufferingBlurTargetDp(
                isBuffering = false,
                supportsRenderEffectBlur = true,
                reduceMotion = false
            )
        )
        assertEquals(
            0.dp,
            computeBufferingBlurTargetDp(
                isBuffering = true,
                supportsRenderEffectBlur = false,
                reduceMotion = false
            )
        )
        assertEquals(
            0.dp,
            computeBufferingBlurTargetDp(
                isBuffering = true,
                supportsRenderEffectBlur = true,
                reduceMotion = true
            )
        )
    }

    @Test
    fun `BufferingOverlayController hides immediately on interaction, keeps MiniPlayer active, and restores only after 2s idle`() = runTest {
        val controller = BufferingOverlayController(scope = this)
        try {
            controller.onPlaybackSignal(isBuffering = true, trackKey = "song_1", generation = 1L)
            assertEquals(BufferingPresentationPhase.WAITING_INITIAL_THRESHOLD, controller.state.value.phase)
            assertFalse(controller.state.value.showCenteredPulse)
            assertFalse(controller.state.value.showMiniPlayerLoading)

            advanceTimeBy(RHYTHM_PULSE_DEBOUNCE_MS + 5)
            runCurrent()
            assertEquals(BufferingPresentationPhase.SHOWING_CENTERED, controller.state.value.phase)
            assertTrue(controller.state.value.showCenteredPulse)
            assertTrue(controller.state.value.showMiniPlayerLoading)

            // Scroll / drag starts -> immediately hides centered pulse while MiniPlayer loading keeps rotating
            controller.onContinuousInteractionStarted("scroll_fling")
            assertEquals(BufferingPresentationPhase.HIDDEN_INTERACTING, controller.state.value.phase)
            assertFalse(controller.state.value.showCenteredPulse)
            assertTrue(controller.state.value.showMiniPlayerLoading)

            // Advance 3s while scroll fling still active -> centered overlay must NOT restore
            advanceTimeBy(3_000L)
            runCurrent()
            assertFalse(controller.state.value.showCenteredPulse)

            // Fling stops -> 2,000ms continuous inactivity countdown begins
            controller.onContinuousInteractionEnded("scroll_fling")
            assertEquals(BufferingPresentationPhase.COUNTDOWN_IDLE_RESTORE, controller.state.value.phase)
            advanceTimeBy(1_500L)
            runCurrent()
            assertFalse(controller.state.value.showCenteredPulse)

            // Another interaction at 1.5s resets full 2s timer
            controller.onTransientInteraction("search_typing")
            advanceTimeBy(1_000L)
            runCurrent()
            assertFalse(controller.state.value.showCenteredPulse)

            // Complete full 2s quiet period while still buffering -> restores cleanly
            advanceTimeBy(RHYTHM_PULSE_IDLE_RESTORE_MS - 1_000L + 5L)
            runCurrent()
            assertEquals(BufferingPresentationPhase.SHOWING_CENTERED, controller.state.value.phase)
            assertTrue(controller.state.value.showCenteredPulse)
            assertTrue(controller.state.value.showMiniPlayerLoading)
        } finally {
            controller.dispose()
        }
    }

    @Test
    fun `BufferingOverlayController cancels timers when playback starts, switches song, or goes offline`() = runTest {
        val controller = BufferingOverlayController(scope = this)
        try {
            // Case 1: Playback starts during 2s countdown -> cancelled permanently
            controller.onPlaybackSignal(isBuffering = true, trackKey = "song_1", generation = 1L)
            advanceTimeBy(RHYTHM_PULSE_DEBOUNCE_MS + 5)
            runCurrent()
            controller.onTransientInteraction("swipe")
            assertEquals(BufferingPresentationPhase.COUNTDOWN_IDLE_RESTORE, controller.state.value.phase)

            advanceTimeBy(500L)
            controller.onPlaybackSignal(isBuffering = false, trackKey = "song_1", generation = 1L)
            assertEquals(BufferingPresentationPhase.IDLE, controller.state.value.phase)
            assertFalse(controller.state.value.showCenteredPulse)
            assertFalse(controller.state.value.showMiniPlayerLoading)

            advanceTimeBy(3_000L)
            runCurrent()
            assertEquals(BufferingPresentationPhase.IDLE, controller.state.value.phase)
            assertFalse(controller.state.value.showCenteredPulse)

            // Case 2: Selecting another song while hidden/counting down invalidates prior timer and binds to latest gen
            controller.onPlaybackSignal(isBuffering = true, trackKey = "song_1", generation = 2L)
            advanceTimeBy(RHYTHM_PULSE_DEBOUNCE_MS + 5)
            runCurrent()
            controller.onTransientInteraction("browse")
            controller.onPlaybackSignal(isBuffering = true, trackKey = "song_2", generation = 3L)
            assertEquals("song_2", controller.state.value.activeTrackKey)
            assertEquals(3L, controller.state.value.activeGeneration)
            assertEquals(BufferingPresentationPhase.WAITING_INITIAL_THRESHOLD, controller.state.value.phase)
            advanceTimeBy(RHYTHM_PULSE_DEBOUNCE_MS + 5)
            runCurrent()
            assertTrue(controller.state.value.showCenteredPulse)

            // Case 3: WaitingForNetwork / offline signal clears overlay immediately
            val activeWhileOffline = isPlaybackActivelyBuffering(
                isPlayerBuffering = true,
                playbackIntent = PlaybackIntent.PLAY,
                isWaitingForNetwork = true
            )
            controller.onPlaybackSignal(isBuffering = activeWhileOffline, trackKey = "song_2", generation = 3L)
            assertEquals(BufferingPresentationPhase.IDLE, controller.state.value.phase)
            assertFalse(controller.state.value.showCenteredPulse)
            assertFalse(controller.state.value.showMiniPlayerLoading)
        } finally {
            controller.dispose()
        }
    }

    @Test
    fun `ResolutionCache prewarmMemoryFromDisk loads valid unexpired entries and purges expired rows`() = runTest {
        val dao = mockk<com.lofiq.core.database.dao.MetadataCacheDao>(relaxed = true)
        val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
        val dispatchers = testDispatchers(StandardTestDispatcher(testScheduler))
        val validResult = ResolutionResult(
            songId = "warm_1",
            streamUrl = "https://aac.saavncdn.com/valid.m4a",
            bitrateKbps = 320,
            mimeType = "audio/mp4",
            providerId = "jiosaavn",
            expiryEpochMs = System.currentTimeMillis() + 60_000L,
            cachePolicyVersion = ResolutionResult.CURRENT_POLICY_VERSION
        )
        val validEntity = com.lofiq.core.database.entities.CachedMetadataEntity(
            key = "res_v6_warm_1_HIGH",
            jsonContent = json.encodeToString(ResolutionResult.serializer(), validResult),
            cachedAt = System.currentTimeMillis(),
            expiresAt = validResult.expiryEpochMs
        )
        val expiredEntity = com.lofiq.core.database.entities.CachedMetadataEntity(
            key = "res_v6_stale_1_HIGH",
            jsonContent = "{}",
            cachedAt = 100L,
            expiresAt = System.currentTimeMillis() - 5_000L
        )
        io.mockk.coEvery { dao.getByPrefix("res_v6_") } returns listOf(validEntity, expiredEntity)

        val cache = ResolutionCache(metadataCacheDao = dao, json = json, dispatchers = dispatchers)
        cache.prewarmMemoryFromDisk(limit = 40)

        // Memory cache hit must avoid subsequent dao.get disk lookup
        val hit = cache.get("warm_1_HIGH")
        assertTrue(hit != null)
        assertEquals("https://aac.saavncdn.com/valid.m4a", hit?.streamUrl)
        io.mockk.coVerify(exactly = 0) { dao.get("res_v6_warm_1_HIGH") }
        io.mockk.coVerify(atLeast = 1) { dao.delete("res_v6_stale_1_HIGH") }
    }

    @Test
    fun `Recently Played Material 3 carousel sizing maintains fixed height and adaptive width-clipped text fade`() {
        val compact = computeRecentlyPlayedCarouselSpec(320f)
        val standard = computeRecentlyPlayedCarouselSpec(390f)
        val large = computeRecentlyPlayedCarouselSpec(720f)

        for (spec in listOf(compact, standard, large)) {
            assertTrue(spec.preferredItemWidthDp > spec.maxSmallItemWidthDp)
            assertTrue(spec.maxSmallItemWidthDp > spec.minSmallItemWidthDp)
            assertTrue(spec.itemHeightDp > 0f)
            assertTrue(spec.itemSpacingDp in 6f..12f)
        }
        assertTrue(compact.preferredItemWidthDp < standard.preferredItemWidthDp)
        assertTrue(standard.preferredItemWidthDp < large.preferredItemWidthDp)

        assertEquals(0f, computeCarouselOverlayTextAlpha(48f, hideThresholdPx = 68f, fullThresholdPx = 104f), 0.0001f)
        assertEquals(0f, computeCarouselOverlayTextAlpha(68f, hideThresholdPx = 68f, fullThresholdPx = 104f), 0.0001f)
        assertEquals(0.5f, computeCarouselOverlayTextAlpha(86f, hideThresholdPx = 68f, fullThresholdPx = 104f), 0.0001f)
        assertEquals(1f, computeCarouselOverlayTextAlpha(104f, hideThresholdPx = 68f, fullThresholdPx = 104f), 0.0001f)
        assertEquals(1f, computeCarouselOverlayTextAlpha(188f, hideThresholdPx = 68f, fullThresholdPx = 104f), 0.0001f)
    }

    @Test
    fun `YouTubeStreamExtractor strictly prefers audio-only streams over combined video-mp4 streams`() {
        val mixed = listOf(
            YouTubeStreamExtractor.ExtractedAudioFormat("https://cdn.example/video.mp4", "video/mp4", 480_000, 200_000L, "aac"),
            YouTubeStreamExtractor.ExtractedAudioFormat("https://cdn.example/aac129.m4a", "audio/mp4", 129_000, 200_000L, "aac"),
            YouTubeStreamExtractor.ExtractedAudioFormat("https://cdn.example/opus160.webm", "audio/webm", 160_000, 200_000L, "opus")
        )
        val pickedHigh = YouTubeStreamExtractor.selectPreferredAudioFormat(mixed, AudioQuality.HIGH)
        val pickedLow = YouTubeStreamExtractor.selectPreferredAudioFormat(mixed, AudioQuality.DATA_SAVER)
        assertEquals("audio/webm", pickedHigh.mimeType)
        assertEquals("audio/mp4", pickedLow.mimeType)

        val videoOnlyFallback = listOf(
            YouTubeStreamExtractor.ExtractedAudioFormat("https://cdn.example/video18.mp4", "video/mp4", 360_000, 200_000L, "aac")
        )
        assertEquals("video/mp4", YouTubeStreamExtractor.selectPreferredAudioFormat(videoOnlyFallback, AudioQuality.HIGH).mimeType)
    }

    private fun createNoOpExoPlayer(): ExoPlayer {
        return Proxy.newProxyInstance(
            ExoPlayer::class.java.classLoader,
            arrayOf(ExoPlayer::class.java)
        ) { _, method, _ ->
            when (method.name) {
                "getPlaybackState" -> Player.STATE_IDLE
                "isPlaying" -> false
                "getPlayWhenReady" -> false
                "getCurrentPosition" -> 0L
                "getDuration" -> 0L
                "getBufferedPosition" -> 0L
                "getAudioSessionId" -> 1
                "getVolume" -> 1f
                "getMediaItemCount" -> 0
                "getCurrentMediaItem" -> null
                "getPlaybackParameters" -> PlaybackParameters.DEFAULT
                else -> {
                    when (method.returnType) {
                        java.lang.Boolean.TYPE -> false
                        java.lang.Integer.TYPE -> 0
                        java.lang.Long.TYPE -> 0L
                        java.lang.Float.TYPE -> 0f
                        else -> null
                    }
                }
            }
        } as ExoPlayer
    }
}
