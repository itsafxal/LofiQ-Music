package com.lofiq.feature.home

import android.content.Context
import android.content.ContextWrapper
import com.lofiq.core.datastore.LofiQPreferences
import com.lofiq.feature.home.discovery.MusicLanguage
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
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
class OnboardingPersistenceTest {

    private lateinit var tempDir: File
    private lateinit var testContext: Context

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("lofiq_onboarding_prefs_test").toFile()
        val base = mockk<Context>(relaxed = true)
        testContext = object : ContextWrapper(base) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = tempDir
        }
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    @Test
    fun `explicit language and artist preferences persist cleanly across DataStore instances and restart`() = runTest {
        val prefs1 = LofiQPreferences(testContext)
        assertFalse(prefs1.onboardingCompleted.first())

        prefs1.saveMusicOnboardingPreferences(
            languages = listOf("Malayalam", "Tamil", "Hindi"),
            artists = listOf("Jakes Bejoy", "Sid Sriram"),
            completed = true,
            accountScope = "guest"
        )

        assertTrue(prefs1.onboardingCompleted.first())
        assertEquals(listOf("Malayalam", "Tamil", "Hindi"), prefs1.preferredMusicLanguages.first())
        assertEquals(listOf("Jakes Bejoy", "Sid Sriram"), prefs1.preferredMusicArtists.first())

        // Simulate app closure (close first DataStore scope before spawning new instance) & restart
        prefs1.closeStoreForTest()
        val prefs2 = LofiQPreferences(testContext)
        try {
            assertTrue(prefs2.onboardingCompleted.first())
            assertEquals(listOf("Malayalam", "Tamil", "Hindi"), prefs2.preferredMusicLanguages.first())
            assertEquals(listOf("Jakes Bejoy", "Sid Sriram"), prefs2.preferredMusicArtists.first())
        } finally {
            prefs2.closeStoreForTest()
        }
    }

    @Test
    fun `bootstrapExistingUserIfNeeded skips onboarding without overwriting later edits and isolates accounts`() = runTest {
        val prefs = LofiQPreferences(testContext)
        try {
            // Existing user migrating with library history
            prefs.bootstrapExistingUserIfNeeded(
                inferredLanguages = listOf("Malayalam", "Tamil"),
                inferredArtists = listOf("Sushin Shyam"),
                accountScope = "guest"
            )
            assertTrue(prefs.onboardingCompleted.first())
            assertEquals(listOf("Malayalam", "Tamil"), prefs.preferredMusicLanguages.first())
            assertEquals(listOf("Sushin Shyam"), prefs.preferredMusicArtists.first())

            // Account switch boundary: Account A does not leak into Account B
            prefs.saveMusicOnboardingPreferences(
                languages = listOf(MusicLanguage.ENGLISH.displayName),
                artists = listOf("Coldplay"),
                completed = true,
                accountScope = "yt_account_b"
            )
            assertEquals(listOf("English"), prefs.preferredMusicLanguages.first())
            assertEquals(listOf("Coldplay"), prefs.preferredMusicArtists.first())

            // Switching back to guest preserves guest's earlier Malayalam preferences intact
            prefs.setPreferenceAccountScope("guest")
            assertEquals(listOf("Malayalam", "Tamil"), prefs.preferredMusicLanguages.first())
            assertEquals(listOf("Sushin Shyam"), prefs.preferredMusicArtists.first())
        } finally {
            prefs.closeStoreForTest()
        }
    }
}
