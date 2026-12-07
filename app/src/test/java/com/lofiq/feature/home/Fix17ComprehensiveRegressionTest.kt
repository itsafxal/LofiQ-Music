package com.lofiq.feature.home

import android.content.Context
import android.content.ContextWrapper
import com.lofiq.auth.AuthRepository
import com.lofiq.auth.UserAccount
import com.lofiq.core.common.ConnectivityState
import com.lofiq.core.common.DispatcherProvider
import com.lofiq.core.common.NetworkConnectivityStatus
import com.lofiq.core.common.NetworkQualityMonitor
import com.lofiq.core.database.dao.MetadataCacheDao
import com.lofiq.core.database.entities.CachedMetadataEntity
import com.lofiq.core.datastore.LofiQPreferences
import com.lofiq.core.model.AudioQuality
import com.lofiq.core.model.Song
import com.lofiq.data.artist.ArtistImageProvider
import com.lofiq.data.artist.ResolvedArtistProfile
import com.lofiq.data.jiosaavn.JioSaavnClient
import com.lofiq.data.model.ArtistCardData
import com.lofiq.data.repository.HomeFeedCacheManager
import com.lofiq.data.repository.LibraryRepository
import com.lofiq.data.spotify.SpotifyAccount
import com.lofiq.data.spotify.SpotifyAuthRepository
import com.lofiq.data.sync.SyncDiagnosticsTracker
import com.lofiq.feature.home.discovery.ArtistIdentityNormalizer
import com.lofiq.feature.home.discovery.DynamicShelfPlanner
import com.lofiq.feature.home.discovery.MusicContentClassifier
import com.lofiq.feature.home.discovery.MusicLanguage
import com.lofiq.feature.home.discovery.PersonalizedTasteProfile
import com.lofiq.feature.home.discovery.RankedArtistAffinity
import com.lofiq.feature.home.discovery.TasteSignalInput
import com.lofiq.feature.home.discovery.UserTasteProfiler
import com.lofiq.feature.onboarding.MusicOnboardingViewModel
import com.lofiq.playback.engine.MusicMood
import com.lofiq.playback.engine.MusicVibeEngine
import com.lofiq.resolver.cache.ResolutionCache
import com.lofiq.resolver.core.ResolveRequest
import com.lofiq.resolver.core.ResolutionResult
import com.lofiq.resolver.core.StreamValidator
import com.lofiq.resolver.core.TrackIdentityMatcher
import com.lofiq.resolver.manager.ResolverManager
import com.lofiq.resolver.providers.JioSaavnProviderAdapter
import com.lofiq.resolver.providers.ProviderAdapter
import com.lofiq.resolver.providers.youtube.YouTubeMetadataProvider
import com.lofiq.resolver.providers.youtube.YouTubeResolver
import com.lofiq.resolver.providers.youtube.YouTubeStreamExtractor
import com.lofiq.ui.navigation.AdaptiveNavigationController
import com.lofiq.ui.navigation.NavScreen
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

@OptIn(ExperimentalCoroutinesApi::class)
class Fix17ComprehensiveRegressionTest {

    private val testDispatcher = StandardTestDispatcher()
    private val unconfinedDispatcher = UnconfinedTestDispatcher()
    private val testDispatchers = object : DispatcherProvider {
        override val main: CoroutineDispatcher = testDispatcher
        override val io: CoroutineDispatcher = testDispatcher
        override val default: CoroutineDispatcher = testDispatcher
        override val unconfined: CoroutineDispatcher = unconfinedDispatcher
    }
    private val json = Json { ignoreUnknownKeys = true; isLenient = true; encodeDefaults = true }
    private lateinit var tempDir: File

    @Before
    fun setUp() {
        Dispatchers.setMain(unconfinedDispatcher)
        tempDir = Files.createTempDirectory("lofiq_fix17_test").toFile()
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        tempDir.deleteRecursively()
    }

    // -------------------------------------------------------------------------
    // 1. Strict Song Identity & Playback Resolution Accuracy
    // -------------------------------------------------------------------------

    @Test
    fun `extractYouTubeVideoId handles raw and yt-prefixed video IDs safely`() {
        assertEquals("dQw4w9WgXcQ", TrackIdentityMatcher.extractYouTubeVideoId("yt_dQw4w9WgXcQ"))
        assertEquals("xTvyyoF_LZY", TrackIdentityMatcher.extractYouTubeVideoId("xTvyyoF_LZY"))
        assertTrue(TrackIdentityMatcher.isExplicitYouTubeId("yt_dQw4w9WgXcQ"))
        assertFalse(TrackIdentityMatcher.isExplicitYouTubeId("123456789"))
        assertNull(TrackIdentityMatcher.extractYouTubeVideoId("12345678901"))
        assertNull(TrackIdentityMatcher.extractYouTubeVideoId("saavn_track_1"))
    }

    @Test
    fun `TrackIdentityMatcher rejects BGM score and instrumental substitutes when vocal song is requested`() {
        val bgmCandidate = TrackIdentityMatcher.CandidateTrack(
            providerId = "youtube",
            providerTrackId = "yt_bgm12345678",
            title = "Illuminati - Background Score (BGM)",
            artist = "Sushin Shyam",
            durationSeconds = 205
        )
        val eval = TrackIdentityMatcher.evaluate(
            requestedTitle = "Illuminati",
            requestedArtist = "Dabzee, Sushin Shyam",
            requestedDurationSec = 212,
            candidate = bgmCandidate
        )
        assertFalse("BGM candidate must not substitute for a vocal track", eval.isAccepted)

        val lofiCandidate = TrackIdentityMatcher.CandidateTrack(
            providerId = "jiosaavn",
            providerTrackId = "js_lofi",
            title = "Kesariya (Lo-Fi Version)",
            artist = "Arijit Singh",
            durationSeconds = 260
        )
        val lofiEval = TrackIdentityMatcher.evaluate(
            requestedTitle = "Kesariya",
            requestedArtist = "Arijit Singh",
            requestedDurationSec = 268,
            candidate = lofiCandidate
        )
        assertFalse("Lo-Fi derivative must not substitute when standard track is requested", lofiEval.isAccepted)
    }

    @Test
    fun `TrackIdentityMatcher rejects conflicting artist on JioSaavn instead of trusting provider unconditionally`() {
        val wrongArtistSameTitle = TrackIdentityMatcher.CandidateTrack(
            providerId = "jiosaavn",
            providerTrackId = "999888777",
            title = "Illuminati",
            artist = "Unrelated Local Band",
            durationSeconds = 210
        )
        val eval = TrackIdentityMatcher.evaluate(
            requestedTitle = "Illuminati",
            requestedArtist = "Dabzee, Sushin Shyam",
            requestedDurationSec = 212,
            candidate = wrongArtistSameTitle
        )
        assertFalse("Conflicting artist must be rejected even on jiosaavn", eval.isAccepted)
    }

    @Test
    fun `Hindi song title containing Tune is preserved while caller tune and flute tune are rejected`() {
        assertFalse(
            "Normal Hindi song 'Tune Jo Na Kaha' must not be rejected",
            TrackIdentityMatcher.isKaraokeOrIncompatibleTrack("Tune Jo Na Kaha", "Mohit Chauhan")
        )
        assertTrue(
            "Caller Tune / Flute Tune / Tune Only must be rejected",
            TrackIdentityMatcher.isKaraokeOrIncompatibleTrack("Aavesham Flute Tune", "Instrumental")
        )
    }

    @Test
    fun `YouTubeResolver extracts stripped yt-prefixed videoId directly without unrelated text search`() = runTest(testDispatcher) {
        val metadataProvider = mockk<YouTubeMetadataProvider>(relaxed = true)
        val streamExtractor = mockk<YouTubeStreamExtractor>()
        val resolver = YouTubeResolver(metadataProvider, streamExtractor)

        coEvery { streamExtractor.extractAudioStream(any()) } answers {
            val req = firstArg<ResolveRequest>()
            ResolutionResult(
                songId = req.songId,
                streamUrl = "https://rr1---sn-audio.googlevideo.com/videoplayback?id=${req.songId}",
                mimeType = "audio/mp4",
                bitrateKbps = 128,
                quality = AudioQuality.HIGH,
                providerId = "youtube"
            )
        }

        val result = resolver.resolve(
            ResolveRequest(
                songId = "yt_xTvyyoF_LZY",
                songTitle = "Illuminati",
                artistName = "Dabzee",
                preferredQuality = AudioQuality.HIGH,
                providerHint = "youtube"
            )
        )

        assertEquals("xTvyyoF_LZY", result.songId)
        coVerify(exactly = 0) { metadataProvider.searchSongs(any(), any()) }
    }

    @Test
    fun `ResolverManager prioritizes YouTube first for explicit yt-prefixed songs even without providerHint`() = runTest(testDispatcher) {
        val dao = mockk<MetadataCacheDao>(relaxed = true)
        val cache = ResolutionCache(dao, json, testDispatchers)
        val validator = mockk<StreamValidator>()
        coEvery { validator.validateStream(any(), any()) } returns true

        val jioSaavn = mockk<ProviderAdapter> {
            every { providerId } returns "jiosaavn"
            every { displayName } returns "JioSaavn"
            coEvery { canHandle(any()) } returns true
            coEvery { resolve(any()) } returns ResolutionResult(
                songId = "yt_xTvyyoF_LZY",
                streamUrl = "https://aac.saavncdn.com/wrong_song.mp4",
                providerId = "jiosaavn",
                quality = AudioQuality.HIGH
            )
        }
        val youtube = mockk<ProviderAdapter> {
            every { providerId } returns "youtube"
            every { displayName } returns "YouTube"
            coEvery { canHandle(any()) } returns true
            coEvery { resolve(any()) } returns ResolutionResult(
                songId = "xTvyyoF_LZY",
                streamUrl = "https://googlevideo.com/exact_track",
                providerId = "youtube",
                quality = AudioQuality.HIGH
            )
        }

        val manager = ResolverManager(setOf(jioSaavn, youtube), cache, validator, testDispatchers)
        val result = manager.resolve(
            ResolveRequest(
                songId = "yt_xTvyyoF_LZY",
                songTitle = "Big Dawgs",
                artistName = "Hanumankind",
                preferredQuality = AudioQuality.HIGH,
                providerHint = null
            )
        )

        assertEquals("youtube", result.providerId)
        coVerify(exactly = 1) { youtube.resolve(any()) }
        coVerify(exactly = 0) { jioSaavn.resolve(any()) }
    }

    @Test
    fun `JioSaavnProviderAdapter never queries getSongDetails directly with a yt_ videoId`() = runTest(testDispatcher) {
        val client = mockk<JioSaavnClient>(relaxed = true)
        val adapter = JioSaavnProviderAdapter(client, testDispatchers)
        try {
            adapter.resolve(
                ResolveRequest(
                    songId = "yt_dQw4w9WgXcQ",
                    songTitle = "Nonexistent Track XYZ123",
                    artistName = "Missing Artist",
                    preferredQuality = AudioQuality.HIGH,
                    allowFallback = true
                )
            )
        } catch (_: Exception) {
            // Expected SourceUnavailable when search returns empty
        }
        coVerify(exactly = 0) { client.getSongDetails("yt_dQw4w9WgXcQ") }
    }

    @Test
    fun `ResolverManager rejects mismatched cached songId instead of serving wrong stream`() = runTest(testDispatcher) {
        val dao = mockk<MetadataCacheDao>(relaxed = true)
        val cache = ResolutionCache(dao, json, testDispatchers)
        val validator = mockk<StreamValidator>()
        coEvery { validator.validateStream(any(), any()) } returns true

        // Poison cache under target key with a different song's ResolutionResult
        cache.put(
            "target_song_HIGH",
            ResolutionResult(
                songId = "different_wrong_song",
                streamUrl = "https://wrong.example.com/wrong.m4a",
                providerId = "jiosaavn",
                quality = AudioQuality.HIGH,
                isCacheable = true
            )
        )

        val validProvider = mockk<ProviderAdapter> {
            every { providerId } returns "jiosaavn"
            every { displayName } returns "JioSaavn"
            coEvery { canHandle(any()) } returns true
            coEvery { resolve(any()) } returns ResolutionResult(
                songId = "target_song",
                streamUrl = "https://correct.example.com/exact.m4a",
                providerId = "jiosaavn",
                quality = AudioQuality.HIGH
            )
        }

        val manager = ResolverManager(setOf(validProvider), cache, validator, testDispatchers)
        val result = manager.resolve(
            ResolveRequest(
                songId = "target_song",
                songTitle = "Correct Song",
                artistName = "Real Artist",
                preferredQuality = AudioQuality.HIGH
            )
        )
        assertEquals("https://correct.example.com/exact.m4a", result.streamUrl)
        assertEquals("target_song", result.songId)
        coVerify(exactly = 1) { validProvider.resolve(any()) }
    }

    // -------------------------------------------------------------------------
    // 2. BGM / Instrumental Filtering & Stale Cache Purging
    // -------------------------------------------------------------------------

    @Test
    fun `MusicContentClassifier excludes BGM and instrumental recordings while preserving Rap and film vocals`() {
        val bgmTrack = Song(id = "bgm1", title = "Vikram Rolex BGM", artist = "Anirudh", durationSeconds = 110, providerId = "youtube")
        val scoreTrack = Song(id = "bgm2", title = "Aavesham Background Score", artist = "Sushin Shyam", durationSeconds = 135, providerId = "youtube")
        val instTrack = Song(id = "inst1", title = "Kesariya Instrumental Version", artist = "Pritam", durationSeconds = 210, providerId = "jiosaavn")
        val karaokeTrack = Song(id = "kar1", title = "Tum Hi Ho Karaoke Track", artist = "Karaoke Studio", durationSeconds = 240, providerId = "youtube")
        val announcementTheme = Song(
            id = "thm1",
            title = "Athiradi Official Announcement Theme",
            artist = "Vishnu Vijay",
            durationSeconds = 95,
            providerId = "jiosaavn"
        )
        val teaserTheme = Song(id = "thm2", title = "Title Teaser Theme", artist = "Anirudh Ravichander", durationSeconds = 88, providerId = "jiosaavn")
        val characterTheme = Song(id = "thm3", title = "Rolex Theme", artist = "Anirudh Ravichander", durationSeconds = 105, providerId = "jiosaavn")

        assertFalse(MusicContentClassifier.classify(bgmTrack).isMusicTrack)
        assertFalse(MusicContentClassifier.classify(scoreTrack).isMusicTrack)
        assertFalse(MusicContentClassifier.classify(instTrack).isMusicTrack)
        assertFalse(MusicContentClassifier.classify(karaokeTrack).isMusicTrack)
        assertFalse(
            "Promotional announcement theme must be excluded from automatic recommendations",
            MusicContentClassifier.classify(announcementTheme).isMusicTrack
        )
        assertFalse(MusicContentClassifier.classify(teaserTheme).isMusicTrack)
        assertFalse(MusicContentClassifier.classify(characterTheme).isMusicTrack)

        val vocalWithThemeWord = Song(
            id = "voc_theme",
            title = "I'll Be There for You (Friends Theme Song)",
            artist = "The Rembrandts",
            album = "Friends (Original TV Soundtrack)",
            durationSeconds = 188,
            providerId = "jiosaavn"
        )
        assertTrue(
            "Legitimate vocal songs containing 'Theme' with song/vocal evidence must remain accepted",
            MusicContentClassifier.classify(vocalWithThemeWord).isMusicTrack
        )

        val vocalFilmSong = Song(
            id = "voc1",
            title = "Malare",
            artist = "Vijay Yesudas",
            album = "Premam (Original Motion Picture Soundtrack)",
            durationSeconds = 312,
            providerId = "jiosaavn"
        )
        val rapSong = Song(
            id = "rap1",
            title = "Big Dawgs",
            artist = "Hanumankind, Kalmi",
            album = "Big Dawgs",
            durationSeconds = 190,
            providerId = "jiosaavn"
        )
        assertTrue(MusicContentClassifier.classify(vocalFilmSong).isMusicTrack)
        assertTrue(MusicContentClassifier.classify(rapSong).isMusicTrack)
    }

    @Test
    fun `HomeFeedCacheManager loadFromDisk purges BGM entries from cached shelves and persists cleaned disk JSON`() = runTest(testDispatcher) {
        val dao = mockk<MetadataCacheDao>(relaxed = true)
        val tracker = mockk<SyncDiagnosticsTracker>(relaxed = true)
        val manager = HomeFeedCacheManager(dao, json, testDispatchers, tracker)

        val validSong = Song(id = "s_valid", title = "Uyire", artist = "Sid Sriram", durationSeconds = 220, providerId = "jiosaavn")
        val bgmSong = Song(id = "s_bgm", title = "Interval BGM Score", artist = "Sushin Shyam", durationSeconds = 120, providerId = "youtube")
        val dirtyEntity = CachedMetadataEntity(
            key = "home_feed_shelf_v2_trending_india",
            jsonContent = json.encodeToString(listOf(validSong, bgmSong)),
            cachedAt = System.currentTimeMillis(),
            expiresAt = System.currentTimeMillis() + 3_600_000L
        )
        coEvery { dao.getByPrefix("home_feed_shelf_v2_") } returns listOf(dirtyEntity)
        coEvery { dao.get("home_feed_artists_v2") } returns null

        val (restoredShelves, _) = manager.loadFromDisk()
        val cleanedList = restoredShelves["trending_india"].orEmpty()
        assertEquals(1, cleanedList.size)
        assertEquals("s_valid", cleanedList.first().id)

        coVerify(exactly = 1) {
            dao.putAll(match { updates ->
                updates.any { it.key == "home_feed_shelf_v2_trending_india" && !it.jsonContent.contains("s_bgm") && it.jsonContent.contains("s_valid") }
            })
        }
    }

    // -------------------------------------------------------------------------
    // 3. Rap & Hip-Hop Discovery
    // -------------------------------------------------------------------------

    @Test
    fun `DynamicShelfPlanner includes Rap and Hip-Hop chip, batch shelves, and language-scoped Rap discovery`() {
        val profile = UserTasteProfiler.buildProfile(
            TasteSignalInput(
                explicitPreferredLanguages = listOf(MusicLanguage.MALAYALAM, MusicLanguage.TAMIL, MusicLanguage.HINDI),
                explicitPreferredArtists = listOf("Sushin Shyam", "Fejo")
            )
        )
        val categories = DynamicShelfPlanner.computeCategories(profile)
        assertTrue("Rap & Hip-Hop category chip must be exposed", categories.contains("Rap & Hip-Hop"))

        val batch1Specs = DynamicShelfPlanner.planBatch(
            profile = profile,
            selectedCategory = "All",
            batch = 1,
            currentYear = 2026,
            alreadyPlannedKeys = emptySet()
        )
        assertTrue(
            "All feed batch 1 must schedule a language-relevant Rap & Hip-Hop shelf",
            batch1Specs.any { it.title.contains("Rap", ignoreCase = true) && it.language == MusicLanguage.MALAYALAM }
        )

        val rapCategorySpecs = DynamicShelfPlanner.planBatch(
            profile = profile,
            selectedCategory = "Rap & Hip-Hop",
            batch = 0,
            currentYear = 2026,
            alreadyPlannedKeys = emptySet()
        )
        assertTrue(
            "Rap & Hip-Hop chip must plan Malayalam Rap discovery cleanly",
            rapCategorySpecs.any { it.query.contains("rap", ignoreCase = true) && it.language == MusicLanguage.MALAYALAM }
        )

        val rapProfile = UserTasteProfiler.buildProfile(
            TasteSignalInput(
                explicitPreferredLanguages = listOf(MusicLanguage.MALAYALAM, MusicLanguage.TAMIL, MusicLanguage.HINDI),
                recentSearches = listOf(com.lofiq.core.model.RecentSearchItem.QueryEntry("malayalam rap cypher", System.currentTimeMillis()))
            )
        )
        val rapAffinityBatch1 = DynamicShelfPlanner.planBatch(
            profile = rapProfile,
            selectedCategory = "All",
            batch = 1,
            currentYear = 2026,
            alreadyPlannedKeys = emptySet()
        )
        assertTrue(
            "Listeners with Rap affinity should get 'Because You Listen to ... Rap' and 'New ... Rap Releases'",
            rapAffinityBatch1.any { it.title.contains("Because You Listen to Malayalam Rap", ignoreCase = true) } &&
                rapAffinityBatch1.any { it.title.contains("New Malayalam Rap Releases", ignoreCase = true) }
        )

        assertEquals(
            MusicMood.RAP_HIPHOP,
            MusicVibeEngine.detectMood("Koottam Cypher", "Fejo, Dabzee", "Malayalam Rap")
        )
    }

    // -------------------------------------------------------------------------
    // 4. Home Button Double-Tap to Top & Controlled Refresh
    // -------------------------------------------------------------------------

    @Test
    fun `AdaptiveNavigationController distinguishes single tap, navigation to Home, and double tap refresh`() {
        val controller = AdaptiveNavigationController(collapseThresholdPx = 100f, expandThresholdPx = 60f)

        // Switching from Library -> Home is navigation only, never double-tap refresh
        val fromLibrary = controller.onHomeButtonActivated(isCurrentlyOnHomeRoot = false, nowMs = 1_000L)
        assertEquals(AdaptiveNavigationController.HomeTapOutcome.NAVIGATED_HOME, fromLibrary)
        assertEquals(0, controller.homeDoubleTapRefreshSignal)

        // Immediate tap on Home root right after navigating does not fire double-tap refresh
        val firstRootTap = controller.onHomeButtonActivated(isCurrentlyOnHomeRoot = true, nowMs = 1_100L)
        assertEquals(AdaptiveNavigationController.HomeTapOutcome.SINGLE_TAP_AT_HOME, firstRootTap)
        assertEquals(0, controller.homeDoubleTapRefreshSignal)

        // Second tap within 350ms on Home root triggers scroll-to-top + refresh once
        val doubleTap = controller.onHomeButtonActivated(isCurrentlyOnHomeRoot = true, nowMs = 1_280L)
        assertEquals(AdaptiveNavigationController.HomeTapOutcome.DOUBLE_TAP_REFRESH, doubleTap)
        assertEquals(1, controller.homeDoubleTapRefreshSignal)

        // Immediate third tap starts a fresh single-tap window (prevents triple-tap duplicate trigger)
        val thirdTap = controller.onHomeButtonActivated(isCurrentlyOnHomeRoot = true, nowMs = 1_360L)
        assertEquals(AdaptiveNavigationController.HomeTapOutcome.SINGLE_TAP_AT_HOME, thirdTap)
        assertEquals(1, controller.homeDoubleTapRefreshSignal)

        // Contextual Library button preservation on Library subpages remains untouched
        controller.acquireCompactLock("library_detail")
        controller.updateEnvironment(route = NavScreen.LIBRARY.route, fullPlayerVisible = false, imeVisible = false)
        assertEquals(NavScreen.LIBRARY, controller.compactNavTarget)
    }

    // -------------------------------------------------------------------------
    // 5. Dynamic Language-Aware Artist Catalogue & Filtering
    // -------------------------------------------------------------------------

    @Test
    fun `MusicOnboardingViewModel supports language filter switching, pagination, and preserves selections`() = runBlocking {
        val base = mockk<Context>(relaxed = true)
        val context = object : ContextWrapper(base) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = tempDir
        }
        val prefs = LofiQPreferences(context)
        try {
            val connectivity = MutableStateFlow(
                ConnectivityState(status = NetworkConnectivityStatus.ONLINE, hasInternetCapability = true, isValidated = true)
            )
            val networkMonitor = mockk<NetworkQualityMonitor>(relaxed = true) {
                every { connectivityState } returns connectivity
                every { isOnlineNow() } returns true
            }
            val artistProvider = mockk<ArtistImageProvider>(relaxed = true) {
                coEvery { discoverDynamicArtistsForLanguage(MusicLanguage.MALAYALAM, 0, any()) } returns listOf(
                    ArtistCardData("uc_fejo", "Fejo", "Malayalam Rap & Hip-Hop", ""),
                    ArtistCardData("uc_sushin", "Sushin Shyam", "Malayalam Artist", "")
                )
                coEvery { discoverDynamicArtistsForLanguage(MusicLanguage.MALAYALAM, 1, any()) } returns listOf(
                    ArtistCardData("uc_vedan", "Vedan", "Malayalam Rap & Hip-Hop", ""),
                    ArtistCardData("uc_dabzee", "Dabzee", "Malayalam Artist", "")
                )
                coEvery { discoverDynamicArtistsForLanguage(MusicLanguage.TAMIL, 0, any()) } returns listOf(
                    ArtistCardData("uc_arivu", "Arivu", "Tamil Rap & Hip-Hop", "")
                )
                coEvery { discoverDynamicArtistsForLanguage(MusicLanguage.HINDI, 0, any()) } returns listOf(
                    ArtistCardData("uc_divine", "Divine", "Hindi Rap & Hip-Hop", "")
                )
                coEvery { resolveArtistProfile(any()) } answers {
                    val name = firstArg<String>()
                    ResolvedArtistProfile(ArtistIdentityNormalizer.canonicalKey(name), "id_$name", name, "")
                }
            }
            val homeCache = mockk<HomeFeedCacheManager>(relaxed = true)
            val libRepo = mockk<LibraryRepository>(relaxed = true) {
                every { observeHistory() } returns flowOf(emptyList())
                every { observeFavorites() } returns flowOf(emptyList())
                every { observeDownloads() } returns flowOf(emptyList())
                coEvery { getAllPlaylistSongsSync(any()) } returns emptyList()
            }
            val authRepo = mockk<AuthRepository>(relaxed = true) {
                every { userAccount } returns flowOf(UserAccount.GUEST)
            }
            val spotifyRepo = mockk<SpotifyAuthRepository>(relaxed = true) {
                every { spotifyAccount } returns flowOf(SpotifyAccount.GUEST)
            }

            val vm = MusicOnboardingViewModel(
                preferences = prefs,
                artistImageProvider = artistProvider,
                homeFeedCacheManager = homeCache,
                libraryRepository = libRepo,
                authRepository = authRepo,
                spotifyAuthRepository = spotifyRepo,
                networkQualityMonitor = networkMonitor
            )

            withTimeout(5_000L) {
                vm.uiState.first { it.gateState != com.lofiq.feature.onboarding.OnboardingGateState.CHECKING }
            }

            vm.toggleLanguage(MusicLanguage.MALAYALAM)
            vm.toggleLanguage(MusicLanguage.TAMIL)
            vm.toggleLanguage(MusicLanguage.HINDI)
            vm.goToNextStep()
            withTimeout(5_000L) {
                vm.uiState.first { it.step == 1 && !it.isLoadingArtists && it.suggestedArtists.any { a -> a.name == "Fejo" } }
            }

            vm.toggleArtist("Fejo")
            assertTrue(vm.uiState.value.selectedArtists.contains("Fejo"))

            // Filter by Tamil -> selected Malayalam artist "Fejo" must remain in selectedArtists
            vm.selectArtistLanguageFilter(MusicLanguage.TAMIL)
            withTimeout(5_000L) {
                vm.uiState.first { it.activeArtistLanguageFilter == MusicLanguage.TAMIL && !it.isLoadingArtists && it.suggestedArtists.any { a -> a.name == "Arivu" } }
            }
            assertTrue(vm.uiState.value.selectedArtists.contains("Fejo"))
            assertEquals(MusicLanguage.TAMIL, vm.uiState.value.activeArtistLanguageFilter)
            assertTrue(vm.uiState.value.suggestedArtists.any { it.name == "Arivu" })

            // Switch to Malayalam and Load More (page 1)
            vm.selectArtistLanguageFilter(MusicLanguage.MALAYALAM)
            withTimeout(5_000L) {
                vm.uiState.first { it.activeArtistLanguageFilter == MusicLanguage.MALAYALAM && !it.isLoadingArtists }
            }
            vm.loadMoreArtists()
            withTimeout(5_000L) {
                vm.uiState.first { !it.isLoadingMoreArtists && it.currentArtistPage == 1 }
            }
            assertEquals(1, vm.uiState.value.currentArtistPage)
            assertTrue(vm.uiState.value.suggestedArtists.any { it.name == "Vedan" })
            assertTrue(vm.uiState.value.suggestedArtists.any { it.name == "Dabzee" })
            assertTrue(vm.uiState.value.selectedArtists.contains("Fejo"))
        } finally {
            prefs.closeStoreForTest()
        }
    }
}
