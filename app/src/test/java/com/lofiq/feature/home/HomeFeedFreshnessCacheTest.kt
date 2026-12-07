package com.lofiq.feature.home

import com.lofiq.core.common.DispatcherProvider
import com.lofiq.core.database.dao.MetadataCacheDao
import com.lofiq.core.database.entities.CachedMetadataEntity
import com.lofiq.core.model.Song
import com.lofiq.data.model.ArtistCardData
import com.lofiq.data.repository.HomeFeedCacheManager
import com.lofiq.feature.home.discovery.TrackInteractionSignal
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class HomeFeedFreshnessCacheTest {

    private val testDispatcher = StandardTestDispatcher()
    private val dispatchers = object : DispatcherProvider {
        override val main: CoroutineDispatcher = testDispatcher
        override val io: CoroutineDispatcher = testDispatcher
        override val default: CoroutineDispatcher = testDispatcher
        override val unconfined: CoroutineDispatcher = testDispatcher
    }
    private val json = Json { ignoreUnknownKeys = true; isLenient = true; encodeDefaults = true }
    private lateinit var metadataCacheDao: MetadataCacheDao
    private lateinit var manager: HomeFeedCacheManager

    @Before
    fun setUp() {
        metadataCacheDao = mockk(relaxed = true)
        manager = HomeFeedCacheManager(metadataCacheDao, json, dispatchers)
    }

    @Test
    fun `isShelfFresh honors per-shelf TTL expiry and expires stale entries`() = runTest(testDispatcher) {
        val sample = listOf(Song(id = "s1", title = "Fresh Track", artist = "Artist", durationSeconds = 180))
        manager.saveShelfWithTtl("trending_now_feed", sample, ttlMs = 60_000L)

        val now = System.currentTimeMillis()
        assertTrue(manager.isShelfFresh("trending_now_feed", nowMs = now + 10_000L))
        assertFalse(manager.isShelfFresh("trending_now_feed", nowMs = now + 120_000L))
    }

    @Test
    fun `loadFromDisk scrubs poisoned YouTube video thumbnails from cached artist cards`() = runTest(testDispatcher) {
        val poisonedArtists = listOf(
            ArtistCardData(
                id = "a1",
                name = "Sushin Shyam",
                artworkUrl = "https://i.ytimg.com/vi/abc123/hqdefault.jpg"
            ),
            ArtistCardData(
                id = "a2",
                name = "Anirudh Ravichander",
                artworkUrl = "https://lh3.googleusercontent.com/real_artist_avatar=s500-c-k-c0x00ffffff-no-rj"
            )
        )
        coEvery { metadataCacheDao.getByPrefix(any()) } returns emptyList()
        coEvery { metadataCacheDao.get("home_feed_artists_v2") } returns CachedMetadataEntity(
            key = "home_feed_artists_v2",
            jsonContent = json.encodeToString(poisonedArtists),
            cachedAt = System.currentTimeMillis()
        )

        val (_, artists) = manager.loadFromDisk()
        assertEquals(2, artists.size)
        assertEquals("", artists[0].artworkUrl)
        assertTrue(artists[1].artworkUrl.contains("real_artist_avatar"))
    }

    @Test
    fun `discovery signals round-trip cleanly through Room metadata cache`() = runTest(testDispatcher) {
        val captured = mutableListOf<CachedMetadataEntity>()
        coEvery { metadataCacheDao.put(capture(captured)) } returns Unit

        val bundle = HomeFeedCacheManager.DiscoverySignalsBundle(
            interactions = listOf(
                TrackInteractionSignal(
                    songId = "yt_1",
                    title = "Song One",
                    artist = "Artist One",
                    playCompleted = true,
                    timestampMs = 123456L
                )
            ),
            dislikedSongIds = setOf("yt_bad"),
            dismissedShelfIds = setOf("shelf_unwanted")
        )
        manager.saveDiscoverySignals(bundle)
        assertEquals(1, captured.size)

        coEvery { metadataCacheDao.get("home_discovery_signals_v1") } returns captured.first()
        val restored = manager.loadDiscoverySignals()

        assertEquals(1, restored.interactions.size)
        assertEquals("yt_1", restored.interactions.first().songId)
        assertTrue(restored.dislikedSongIds.contains("yt_bad"))
        assertTrue(restored.dismissedShelfIds.contains("shelf_unwanted"))
        coVerify { metadataCacheDao.put(any()) }
    }
}
