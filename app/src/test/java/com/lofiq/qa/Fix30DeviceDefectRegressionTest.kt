package com.lofiq.qa

import android.content.Context
import com.lofiq.core.common.DispatcherProvider
import com.lofiq.core.database.dao.MetadataCacheDao
import com.lofiq.core.model.Song
import com.lofiq.data.lyrics.LyricsRepository
import com.lofiq.data.lyrics.model.LyricsResult
import com.lofiq.data.lyrics.model.LyricsSyncType
import com.lofiq.data.lyrics.provider.BetterLyricsProvider
import com.lofiq.data.lyrics.provider.KugouLyricsProvider
import com.lofiq.data.lyrics.provider.LrcLibLyricsProvider
import com.lofiq.data.lyrics.translation.LyricsTranslationProvider
import com.lofiq.feature.home.discovery.LanguageAffinityProfile
import com.lofiq.feature.home.discovery.MusicLanguage
import com.lofiq.feature.home.discovery.PersonalizedTasteProfile
import com.lofiq.feature.home.discovery.RecommendationQualityGate
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class Fix30DeviceDefectRegressionTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun resolveProjectFile(relativePath: String): File {
        val candidates = listOf(
            File(relativePath),
            File("app/$relativePath"),
            File("../$relativePath"),
            File("../app/$relativePath")
        )
        return candidates.firstOrNull { it.exists() }
            ?: error("Could not locate $relativePath from ${File(".").absolutePath}")
    }

    @Test
    fun manifestDeclaresWorkManagerSystemForegroundServiceDataSync() {
        val manifest = resolveProjectFile("src/main/AndroidManifest.xml").readText()
        assertTrue(
            "AndroidManifest.xml must declare WorkManager SystemForegroundService",
            manifest.contains("androidx.work.impl.foreground.SystemForegroundService")
        )
        val serviceBlock = Regex(
            """<service[^>]*SystemForegroundService[\s\S]*?/>"""
        ).find(manifest)?.value.orEmpty()
        assertTrue(
            "SystemForegroundService must declare android:foregroundServiceType=\"dataSync\"",
            serviceBlock.contains("""android:foregroundServiceType="dataSync"""")
        )
        assertTrue(
            "SystemForegroundService must include tools:node=\"merge\"",
            serviceBlock.contains("""tools:node="merge"""")
        )
    }

    @Test
    fun qualityGateRejectsForeignDjSpamFromMalayalamDiscoveryAndQuickPicks() {
        val profile = PersonalizedTasteProfile(
            isColdStart = false,
            topArtists = emptyList(),
            languageProfile = LanguageAffinityProfile(scores = mapOf(MusicLanguage.MALAYALAM to 18.0)),
            explicitLanguages = listOf(MusicLanguage.MALAYALAM, MusicLanguage.TAMIL, MusicLanguage.ENGLISH),
            explicitArtists = listOf("Sujatha Mohan", "A.R. Rahman"),
            heavyRotationSongs = emptyList(),
            dislikedSongIds = emptySet()
        )

        val candidates = listOf(
            Song(
                id = "yt_foreign_dj",
                title = "Deep loneliness",
                artist = "Dj Sereno Bom-Official, Joao Teresa Marques De Matos Cambinda",
                album = "",
                durationSeconds = 210L,
                providerId = "youtube",
                language = ""
            ),
            Song(
                id = "saavn_malayalam",
                title = "Thammil Thammil",
                artist = "Vidyasagar, Udit Narayan & Sujatha Mohan",
                album = "Malayalam Film",
                durationSeconds = 260L,
                providerId = "jiosaavn",
                language = "Malayalam"
            ),
            Song(
                id = "saavn_theerame",
                title = "Theerame",
                artist = "Sushin Shyam, K. S. Chithra & Sooraj Santhosh",
                album = "Malik",
                durationSeconds = 264L,
                providerId = "jiosaavn",
                language = "Malayalam"
            )
        )

        val curated = RecommendationQualityGate.curateCandidates(
            candidates = candidates,
            profile = profile,
            targetLanguage = MusicLanguage.MALAYALAM,
            limit = 10
        )

        assertFalse(
            "Untagged foreign DJ upload must never pass regional discovery gate",
            curated.any { it.id == "yt_foreign_dj" }
        )
        assertTrue(
            "Genuine Malayalam vocal tracks must remain",
            curated.any { it.id == "saavn_theerame" }
        )
    }

    @Test
    fun lyricsRepositoryContinuesPastPlaceholderInstrumentalStub() = runBlocking {
        val song = Song(
            id = "saavn_theerame",
            title = "Theerame",
            artist = "K. S. Chithra",
            album = "Malik",
            durationSeconds = 264L,
            providerId = "jiosaavn"
        )

        val lrcLibStub = mockk<LrcLibLyricsProvider>()
        every { lrcLibStub.name } returns "LRCLIB"
        coEvery { lrcLibStub.getLyricsForSong(song) } returns LyricsResult(
            lrcText = "[00:10.00] ♪ Instrumental ♪",
            plainText = null,
            source = "LRCLIB",
            matchedTitle = "Theerame",
            matchedArtist = "K. S. Chithra",
            matchedDurationSec = 264L,
            isInstrumental = false
        )

        val kugouReal = mockk<KugouLyricsProvider>()
        every { kugouReal.name } returns "Kugou"
        coEvery { kugouReal.getLyricsForSong(song) } returns LyricsResult(
            lrcText = "[00:12.00] Theerame theerame\n[00:18.00] Kaathirunnu njan\n[00:24.00] Pookkal viriyum",
            plainText = null,
            source = "Kugou",
            matchedTitle = "Theerame",
            matchedArtist = "K. S. Chithra",
            matchedDurationSec = 264L,
            isInstrumental = false
        )

        val betterMock = mockk<BetterLyricsProvider>()
        every { betterMock.name } returns "BetterLyrics"
        coEvery { betterMock.getLyricsForSong(song) } returns null

        val txMock = mockk<LyricsTranslationProvider>(relaxed = true)
        val cacheDao = mockk<MetadataCacheDao>(relaxed = true)
        coEvery { cacheDao.get(any()) } returns null

        val mockContext = mockk<Context>(relaxed = true)
        every { mockContext.filesDir } returns tempFolder.root
        val dispatchers = object : DispatcherProvider {
            override val main: CoroutineDispatcher = Dispatchers.Unconfined
            override val io: CoroutineDispatcher = Dispatchers.Unconfined
            override val default: CoroutineDispatcher = Dispatchers.Unconfined
            override val unconfined: CoroutineDispatcher = Dispatchers.Unconfined
        }

        val repo = LyricsRepository(
            context = mockContext,
            lrcLibProvider = lrcLibStub,
            kugouProvider = kugouReal,
            betterLyricsProvider = betterMock,
            translationProvider = txMock,
            metadataCacheDao = cacheDao,
            dispatchers = dispatchers
        )

        val resolved = repo.getLyrics(song)
        assertEquals("Kugou", resolved.source)
        assertEquals(LyricsSyncType.LINE_SYNCED, resolved.syncType)
        assertTrue(resolved.lines.size >= 3)
    }

    @Test
    fun equalizerBottomSheetAndMediaSessionServiceHaveSafetyAndA11yGuards() {
        val eqSheet = resolveProjectFile("src/main/java/com/lofiq/feature/equalizer/EqualizerBottomSheet.kt").readText()
        assertTrue(
            "EqualizerBottomSheet master switch must expose contentDescription",
            eqSheet.contains("""contentDescription = "Enable Equalizer"""")
        )

        val sessionService = resolveProjectFile("src/main/java/com/lofiq/playback/service/LofiQMediaSessionService.kt").readText()
        assertTrue(
            "LofiQMediaSessionService must catch ForegroundServiceStartNotAllowedException on background updates",
            sessionService.contains("ForegroundServiceStartNotAllowedException") &&
                sessionService.contains("NOTIFICATION_FGS_DENIED")
        )
    }
}
