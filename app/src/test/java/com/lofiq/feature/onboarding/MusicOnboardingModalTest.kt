package com.lofiq.feature.onboarding

import android.content.Context
import android.content.ContextWrapper
import com.lofiq.auth.AuthRepository
import com.lofiq.auth.UserAccount
import com.lofiq.core.common.ConnectivityState
import com.lofiq.core.common.NetworkConnectivityStatus
import com.lofiq.core.common.NetworkQualityMonitor
import com.lofiq.core.datastore.LofiQPreferences
import com.lofiq.core.model.Song
import com.lofiq.data.artist.ArtistImageProvider
import com.lofiq.data.artist.ResolvedArtistProfile
import com.lofiq.data.repository.HomeFeedCacheManager
import com.lofiq.data.repository.LibraryRepository
import com.lofiq.data.spotify.SpotifyAccount
import com.lofiq.data.spotify.SpotifyAuthRepository
import com.lofiq.feature.home.discovery.ArtistIdentityNormalizer
import com.lofiq.feature.home.discovery.MusicLanguage
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

@OptIn(ExperimentalCoroutinesApi::class)
class MusicOnboardingModalTest {

    private val mainDispatcher = UnconfinedTestDispatcher()
    private lateinit var tempDir: File
    private lateinit var prefs: LofiQPreferences
    private lateinit var artistImageProvider: ArtistImageProvider
    private lateinit var homeFeedCacheManager: HomeFeedCacheManager
    private lateinit var libraryRepository: LibraryRepository
    private lateinit var authRepository: AuthRepository
    private lateinit var spotifyAuthRepository: SpotifyAuthRepository
    private lateinit var connectivityFlow: MutableStateFlow<ConnectivityState>
    private lateinit var networkQualityMonitor: NetworkQualityMonitor

    private fun resolveMainKotlinRoot(): File {
        val candidates = listOf(
            File("src/main/java/com/lofiq"),
            File("app/src/main/java/com/lofiq")
        )
        return candidates.firstOrNull { it.isDirectory }
            ?: error("Unable to locate app/src/main/java/com/lofiq from ${File(".").absolutePath}")
    }

    @Before
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
        tempDir = Files.createTempDirectory("lofiq_onboarding_modal_test").toFile()
        val base = mockk<Context>(relaxed = true)
        val context = object : ContextWrapper(base) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = tempDir
        }
        prefs = LofiQPreferences(context)
        artistImageProvider = mockk(relaxed = true) {
            coEvery { resolveArtistProfile(any()) } answers {
                val name = firstArg<String>()
                ResolvedArtistProfile(
                    canonicalKey = ArtistIdentityNormalizer.canonicalKey(name),
                    canonicalId = "artist_${name.lowercase()}",
                    displayName = name,
                    portraitUrl = "https://example.com/${name.lowercase()}.jpg",
                    source = "test"
                )
            }
        }
        homeFeedCacheManager = mockk(relaxed = true)
        libraryRepository = mockk(relaxed = true) {
            every { observeHistory() } returns flowOf(emptyList())
            every { observeFavorites() } returns flowOf(emptyList())
            every { observeDownloads() } returns flowOf(emptyList())
            coEvery { getAllPlaylistSongsSync(any()) } returns emptyList()
        }
        authRepository = mockk(relaxed = true) {
            every { userAccount } returns flowOf(UserAccount.GUEST)
        }
        spotifyAuthRepository = mockk(relaxed = true) {
            every { spotifyAccount } returns flowOf(SpotifyAccount.GUEST)
        }
        connectivityFlow = MutableStateFlow(
            ConnectivityState(
                status = NetworkConnectivityStatus.ONLINE,
                hasInternetCapability = true,
                isValidated = true
            )
        )
        networkQualityMonitor = mockk(relaxed = true) {
            every { connectivityState } returns connectivityFlow
            every { isOnlineNow() } answers { connectivityFlow.value.isOnlineAndValidated }
        }
    }

    @After
    fun tearDown() {
        runBlocking {
            prefs.closeStoreForTest()
        }
        Dispatchers.resetMain()
        tempDir.deleteRecursively()
    }

    private fun createViewModel(): MusicOnboardingViewModel = MusicOnboardingViewModel(
        preferences = prefs,
        artistImageProvider = artistImageProvider,
        homeFeedCacheManager = homeFeedCacheManager,
        libraryRepository = libraryRepository,
        authRepository = authRepository,
        spotifyAuthRepository = spotifyAuthRepository,
        networkQualityMonitor = networkQualityMonitor
    )

    private suspend fun awaitGateResolved(vm: MusicOnboardingViewModel): MusicOnboardingUiState {
        return withTimeout(5_000L) {
            vm.uiState.first { it.gateState != OnboardingGateState.CHECKING }
        }
    }

    @Test
    fun `fresh install forces onboarding modal and blocks step progression until 3 languages are selected`() = runBlocking {
        val vm = createViewModel()
        val initial = awaitGateResolved(vm)

        assertEquals(OnboardingGateState.SHOW_ONBOARDING, initial.gateState)
        assertEquals(0, initial.step)
        assertFalse(initial.canProceedFromLanguages)

        // 1 language -> blocked
        vm.toggleLanguage(MusicLanguage.MALAYALAM)
        assertEquals(1, vm.uiState.value.distinctLanguageCount)
        assertFalse(vm.uiState.value.canProceedFromLanguages)
        vm.goToNextStep()
        assertEquals(0, vm.uiState.value.step)

        // 2 languages -> still blocked
        vm.toggleLanguage(MusicLanguage.TAMIL)
        assertEquals(2, vm.uiState.value.distinctLanguageCount)
        assertFalse(vm.uiState.value.canProceedFromLanguages)
        vm.goToNextStep()
        assertEquals(0, vm.uiState.value.step)

        // Premature save must also refuse completion
        var callbackFired = false
        vm.saveAndComplete { _, _ -> callbackFired = true }
        assertFalse(callbackFired)
        assertEquals(OnboardingGateState.SHOW_ONBOARDING, vm.uiState.value.gateState)

        // 3rd language unlocks Continue -> Step 2
        vm.toggleLanguage(MusicLanguage.HINDI)
        assertEquals(3, vm.uiState.value.distinctLanguageCount)
        assertTrue(vm.uiState.value.canProceedFromLanguages)
        vm.goToNextStep()
        assertEquals(1, vm.uiState.value.step)
    }

    @Test
    fun `step 2 Skip Artists saves the mandatory 3+ languages and unlocks HomeScreen immediately`() = runBlocking {
        val vm = createViewModel()
        awaitGateResolved(vm)

        vm.toggleLanguage(MusicLanguage.MALAYALAM)
        vm.toggleLanguage(MusicLanguage.TAMIL)
        vm.toggleLanguage(MusicLanguage.ENGLISH)
        vm.goToNextStep()
        assertEquals(1, vm.uiState.value.step)

        var completedLangs: List<MusicLanguage> = emptyList()
        var completedArtists: List<String> = listOf("stale")
        vm.skipArtistsAndComplete { langs, artists ->
            completedLangs = langs
            completedArtists = artists
        }
        val completedState = withTimeout(5_000L) {
            vm.uiState.first { it.gateState == OnboardingGateState.COMPLETED }
        }

        assertEquals(OnboardingGateState.COMPLETED, completedState.gateState)
        assertEquals(listOf(MusicLanguage.MALAYALAM, MusicLanguage.TAMIL, MusicLanguage.ENGLISH), completedLangs)
        assertTrue(completedArtists.isEmpty())
        assertTrue(prefs.onboardingCompleted.first())
        assertEquals(listOf("Malayalam", "Tamil", "English"), prefs.preferredMusicLanguages.first())
        coVerify(atLeast = 1) { homeFeedCacheManager.invalidatePersonalizedRecommendations() }
    }

    @Test
    fun `previously skipped or under-specified user re-prompts modal with preselected languages while preserving favorites`() = runBlocking {
        prefs.saveMusicOnboardingPreferences(
            languages = listOf("Malayalam", "Tamil"), // only 2 languages (< 3)
            artists = listOf("Sid Sriram"),
            completed = true,
            accountScope = "guest"
        )
        every { libraryRepository.observeFavorites() } returns flowOf(
            listOf(Song("fav1", "Parayuvaan", "Sid Sriram", album = "Ishq Malayalam", language = "Malayalam"))
        )

        val vm = createViewModel()
        val state = awaitGateResolved(vm)

        assertEquals(OnboardingGateState.SHOW_ONBOARDING, state.gateState)
        assertEquals(listOf(MusicLanguage.MALAYALAM, MusicLanguage.TAMIL), state.selectedLanguages)
        assertEquals(listOf("Sid Sriram"), state.selectedArtists)

        // Adding 1 more completes smoothly
        vm.toggleLanguage(MusicLanguage.HINDI)
        vm.goToNextStep()
        vm.saveAndComplete { _, _ -> }
        val completedState = withTimeout(5_000L) {
            vm.uiState.first { it.gateState == OnboardingGateState.COMPLETED }
        }

        assertEquals(OnboardingGateState.COMPLETED, completedState.gateState)
        assertEquals(listOf("Malayalam", "Tamil", "Hindi"), prefs.preferredMusicLanguages.first())
        assertEquals(listOf("Sid Sriram"), prefs.preferredMusicArtists.first())
    }

    @Test
    fun `returning user with 3+ completed languages launches directly to COMPLETED without popup`() = runBlocking {
        prefs.saveMusicOnboardingPreferences(
            languages = listOf("Malayalam", "Tamil", "Hindi"),
            artists = listOf("Jakes Bejoy"),
            completed = true,
            accountScope = "guest"
        )

        val vm = createViewModel()
        val state = awaitGateResolved(vm)

        assertEquals(OnboardingGateState.COMPLETED, state.gateState)
        assertEquals(listOf(MusicLanguage.MALAYALAM, MusicLanguage.TAMIL, MusicLanguage.HINDI), state.selectedLanguages)
        assertEquals(listOf("Jakes Bejoy"), state.selectedArtists)
    }

    @Test
    fun `offline Step 2 suggests language artists cleanly and allows completion without internet`() = runBlocking {
        connectivityFlow.value = ConnectivityState(
            status = NetworkConnectivityStatus.OFFLINE,
            hasInternetCapability = false,
            isValidated = false
        )
        val vm = createViewModel()
        awaitGateResolved(vm)

        assertTrue(vm.uiState.value.isOffline)
        vm.toggleLanguage(MusicLanguage.MALAYALAM)
        vm.toggleLanguage(MusicLanguage.TAMIL)
        vm.toggleLanguage(MusicLanguage.HINDI)
        vm.goToNextStep()

        val loadedStep2 = withTimeout(5_000L) {
            vm.uiState.first { it.step == 1 && !it.isLoadingArtists && it.suggestedArtists.isNotEmpty() }
        }
        assertEquals(1, loadedStep2.step)
        assertTrue("Offline catalog artist suggestions must still populate", loadedStep2.suggestedArtists.isNotEmpty())

        var finished = false
        vm.saveAndComplete { _, _ -> finished = true }
        val doneState = withTimeout(5_000L) {
            vm.uiState.first { it.gateState == OnboardingGateState.COMPLETED }
        }
        assertTrue(finished)
        assertEquals(OnboardingGateState.COMPLETED, doneState.gateState)
    }

    @Test
    fun `user who previously skipped onboarding cannot bypass mandatory selection via inferred history`() = runBlocking {
        // Simulate old FIX 14 skip: onboardingCompleted=true with 0 saved languages, despite 3-language listening history
        prefs.saveMusicOnboardingPreferences(
            languages = emptyList(),
            artists = emptyList(),
            completed = true,
            accountScope = "guest"
        )
        every { libraryRepository.observeHistory() } returns flowOf(
            listOf(
                Song("h1", "Parayuvaan", "Sid Sriram", album = "Ishq", language = "Malayalam"),
                Song("h2", "Munbe Vaa", "Shreya Ghoshal", album = "Sillunu Oru Kaadhal", language = "Tamil"),
                Song("h3", "Tum Hi Ho", "Arijit Singh", album = "Aashiqui 2", language = "Hindi")
            )
        )

        val vm = createViewModel()
        val state = awaitGateResolved(vm)

        assertEquals(OnboardingGateState.SHOW_ONBOARDING, state.gateState)
        assertTrue(
            "Skipped user must explicitly pick >= 3 languages rather than getting inferred languages pre-checked",
            state.selectedLanguages.isEmpty()
        )
        assertFalse(state.canProceedFromLanguages)
    }

    @Test
    fun `legacy user with 3+ inferred languages from rich history bootstraps to COMPLETED without modal`() = runBlocking {
        every { libraryRepository.observeHistory() } returns flowOf(
            listOf(
                Song("h1", "Parayuvaan", "Sid Sriram", album = "Ishq", language = "Malayalam"),
                Song("h2", "Munbe Vaa", "Shreya Ghoshal", album = "Sillunu Oru Kaadhal", language = "Tamil"),
                Song("h3", "Tum Hi Ho", "Arijit Singh", album = "Aashiqui 2", language = "Hindi")
            )
        )

        val vm = createViewModel()
        val state = awaitGateResolved(vm)

        assertEquals(OnboardingGateState.COMPLETED, state.gateState)
        assertTrue(
            state.selectedLanguages.containsAll(
                listOf(MusicLanguage.MALAYALAM, MusicLanguage.TAMIL, MusicLanguage.HINDI)
            )
        )
        assertTrue(prefs.onboardingCompleted.first())
    }

    @Test
    fun `centered Liquid Glass modal and MainScreen blur invariants match FIX 16 specification`() {
        val root = resolveMainKotlinRoot()
        val onboardingScreenKt = File(root, "feature/onboarding/MusicOnboardingScreen.kt").readText()
        val onboardingVmKt = File(root, "feature/onboarding/MusicOnboardingViewModel.kt").readText()
        val mainScreenKt = File(root, "ui/navigation/MainScreen.kt").readText()

        // Centered Liquid Glass Modal container & non-dismissible scrim
        assertTrue(onboardingScreenKt.contains("GlassPreset.MODAL"))
        assertTrue(onboardingScreenKt.contains(".widthIn(max = 520.dp)"))
        assertTrue(onboardingScreenKt.contains(".heightIn(max = 660.dp)"))
        assertTrue(onboardingScreenKt.contains(".imePadding()"))
        assertTrue(onboardingScreenKt.contains(".systemBarsPadding()"))
        assertTrue(onboardingScreenKt.contains("contentAlignment = Alignment.Center"))
        assertTrue(onboardingScreenKt.contains("BackHandler(enabled = state.step > 0 && !state.isSaving)"))
        assertTrue(onboardingScreenKt.contains("semantics { selected = isSelected }"))

        // No Step 1 Skip button; Skip Artists exists cleanly on Step 2
        assertFalse(onboardingScreenKt.contains("skipOnboarding"))
        assertFalse(onboardingVmKt.contains("fun skipOnboarding"))
        assertTrue(onboardingScreenKt.contains("\"Skip Artists\""))
        assertTrue(onboardingScreenKt.contains("viewModel.skipArtistsAndComplete"))

        // Mandatory >= 3 language rule in both Onboarding & Settings MusicPreferencesScreen
        assertTrue(onboardingVmKt.contains("const val MIN_REQUIRED_LANGUAGES = 3"))
        assertTrue(onboardingScreenKt.contains("enabled = canContinue"))
        assertTrue(onboardingScreenKt.contains("enabled = canSavePreferences"))

        // MainScreen only blurs background while onboarding popup is visible & animates popup exit cleanly
        assertTrue(mainScreenKt.contains("isOnboardingVisible = onboardingState.gateState == com.lofiq.feature.onboarding.OnboardingGateState.SHOW_ONBOARDING"))
        assertTrue(mainScreenKt.contains("Modifier.blur("))
        assertTrue(mainScreenKt.contains("visible = isOnboardingVisible"))
    }
}
