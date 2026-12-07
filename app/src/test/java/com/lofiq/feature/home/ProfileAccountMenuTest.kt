package com.lofiq.feature.home

import android.content.Context
import com.lofiq.auth.AuthRepository
import com.lofiq.auth.UserAccount
import com.lofiq.core.common.DispatcherProvider
import com.lofiq.core.database.dao.FavoriteDao
import com.lofiq.core.database.dao.PlaylistDao
import com.lofiq.core.database.dao.SongDao
import com.lofiq.data.repository.MusicRepository
import com.lofiq.data.spotify.SpotifyAuthRepository
import com.lofiq.data.spotify.SpotifyImportHelper
import com.lofiq.data.spotify.SpotifyTokenManager
import com.lofiq.data.spotify.SpotifyWebClient
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

@OptIn(ExperimentalCoroutinesApi::class)
class ProfileAccountMenuTest {

    private val testDispatcher = StandardTestDispatcher()
    private val testDispatchers = object : DispatcherProvider {
        override val main: CoroutineDispatcher = testDispatcher
        override val io: CoroutineDispatcher = testDispatcher
        override val default: CoroutineDispatcher = testDispatcher
        override val unconfined: CoroutineDispatcher = testDispatcher
    }

    private lateinit var tempDir: File

    @Before
    fun setup() {
        tempDir = Files.createTempDirectory("lofiq_profile_menu_test").toFile()
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    @Test
    fun `resolveAccountSubtitle prefers email then channelId then logged-in or guest fallback`() {
        val withEmailAndChannel = UserAccount(
            name = "Afsal",
            email = "afsal@example.com",
            channelId = "UC123",
            isLoggedIn = true
        )
        assertEquals("afsal@example.com", resolveAccountSubtitle(withEmailAndChannel))

        val withHandleOnly = UserAccount(
            name = "Afsal",
            email = null,
            channelId = "@afsal_music",
            isLoggedIn = true
        )
        assertEquals("@afsal_music", resolveAccountSubtitle(withHandleOnly))

        val connectedNoDetails = UserAccount(
            name = "Afsal",
            email = "",
            channelId = null,
            isLoggedIn = true
        )
        assertEquals("YouTube Music Account", resolveAccountSubtitle(connectedNoDetails))

        assertEquals(
            "Connect YouTube to sync your library",
            resolveAccountSubtitle(UserAccount.GUEST)
        )
    }

    @Test
    fun `AuthRepository signOut immediately clears YouTube session and cached headers without touching other stores`() = runTest(testDispatcher) {
        val context = mockk<Context>(relaxed = true)
        every { context.applicationContext } returns context
        every { context.filesDir } returns tempDir

        val json = Json { ignoreUnknownKeys = true; isLenient = true }
        val authRepository = AuthRepository(
            context = context,
            okHttpClient = mockk<OkHttpClient>(relaxed = true),
            json = json,
            dispatchers = testDispatchers
        )
        runCurrent()

        val result = authRepository.saveCookiesAndSyncProfile(
            cookies = "SAPISID=test_sapisid_value; SID=test_sid",
            preExtractedAccount = UserAccount(
                name = "LofiQ Listener",
                email = "listener@youtube.test",
                avatarUrl = "https://yt3.ggpht.com/avatar.jpg",
                channelId = "UC_TEST_123",
                isLoggedIn = true
            )
        )
        runCurrent()

        assertTrue(result.isSuccess)
        val loggedInAccount = authRepository.userAccount.first()
        assertTrue(loggedInAccount.isLoggedIn)
        assertEquals("LofiQ Listener", loggedInAccount.name)
        assertEquals("listener@youtube.test", loggedInAccount.email)
        assertEquals("https://yt3.ggpht.com/avatar.jpg", loggedInAccount.avatarUrl)
        assertTrue(authRepository.getCachedAuthHeaders().isNotEmpty())

        // Disconnect YouTube via signOut()
        authRepository.signOut()
        runCurrent()

        assertNull("Cached cookies must be cleared immediately on signOut", authRepository.getCachedCookies())
        assertTrue("Cached auth headers must be empty after signOut", authRepository.getCachedAuthHeaders().isEmpty())
        val afterDisconnect = authRepository.userAccount.first()
        assertFalse("userAccount must immediately become disconnected", afterDisconnect.isLoggedIn)
        assertEquals(UserAccount.GUEST, afterDisconnect)
    }

    @Test
    fun `resolveProfileMenuActions preserves exact four-item action order across all YouTube and Spotify states`() {
        assertEquals(
            listOf(
                ProfileMenuActionType.YOUTUBE_CONNECT,
                ProfileMenuActionType.SPOTIFY_CONNECT,
                ProfileMenuActionType.LIVE_ROOM,
                ProfileMenuActionType.SETTINGS
            ),
            resolveProfileMenuActions(isLoggedIn = false, isSpotifyLoggedIn = false)
        )

        assertEquals(
            listOf(
                ProfileMenuActionType.YOUTUBE_DISCONNECT,
                ProfileMenuActionType.SPOTIFY_CONNECT,
                ProfileMenuActionType.LIVE_ROOM,
                ProfileMenuActionType.SETTINGS
            ),
            resolveProfileMenuActions(isLoggedIn = true, isSpotifyLoggedIn = false)
        )

        assertEquals(
            listOf(
                ProfileMenuActionType.YOUTUBE_CONNECT,
                ProfileMenuActionType.SPOTIFY_DISCONNECT,
                ProfileMenuActionType.LIVE_ROOM,
                ProfileMenuActionType.SETTINGS
            ),
            resolveProfileMenuActions(isLoggedIn = false, isSpotifyLoggedIn = true)
        )

        assertEquals(
            listOf(
                ProfileMenuActionType.YOUTUBE_DISCONNECT,
                ProfileMenuActionType.SPOTIFY_DISCONNECT,
                ProfileMenuActionType.LIVE_ROOM,
                ProfileMenuActionType.SETTINGS
            ),
            resolveProfileMenuActions(isLoggedIn = true, isSpotifyLoggedIn = true)
        )
    }

    @Test
    fun `disconnecting Spotify leaves YouTube AuthRepository state intact`() = runTest(testDispatcher) {
        val context = mockk<Context>(relaxed = true)
        every { context.applicationContext } returns context
        every { context.filesDir } returns tempDir

        val json = Json { ignoreUnknownKeys = true; isLenient = true }
        val authRepository = AuthRepository(
            context = context,
            okHttpClient = mockk<OkHttpClient>(relaxed = true),
            json = json,
            dispatchers = testDispatchers
        )
        val tokenManager = mockk<SpotifyTokenManager>(relaxed = true)
        val spotifyRepo = SpotifyAuthRepository(
            context = context,
            songDao = mockk<SongDao>(relaxed = true),
            favoriteDao = mockk<FavoriteDao>(relaxed = true),
            playlistDao = mockk<PlaylistDao>(relaxed = true),
            musicRepository = mockk<MusicRepository>(relaxed = true),
            spotifyImportHelper = mockk<SpotifyImportHelper>(relaxed = true),
            tokenManager = tokenManager,
            spotifyWebClient = mockk<SpotifyWebClient>(relaxed = true),
            dispatchers = testDispatchers
        )
        runCurrent()

        authRepository.saveCookiesAndSyncProfile(
            cookies = "SAPISID=yt_test; SID=yt_sid",
            preExtractedAccount = UserAccount(name = "Afsal", isLoggedIn = true)
        )
        runCurrent()
        assertTrue(authRepository.userAccount.first().isLoggedIn)

        spotifyRepo.signOut()
        runCurrent()

        coVerify(exactly = 1) { tokenManager.clearSession() }
        assertTrue(
            "YouTube connection must remain intact when disconnecting Spotify",
            authRepository.userAccount.first().isLoggedIn
        )
    }

    @Test
    fun `computeProfileMenuWidthDp produces wide bounded floating panel width`() {
        assertEquals(288.6f, computeProfileMenuWidthDp(390), 0.5f)
        assertEquals(304.88f, computeProfileMenuWidthDp(412), 0.5f)
        assertEquals(336f, computeProfileMenuWidthDp(600), 0.5f)
    }
}
