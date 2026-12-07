package com.lofiq.feature.home

import com.lofiq.core.common.DispatcherProvider
import com.lofiq.core.database.dao.MetadataCacheDao
import com.lofiq.core.database.entities.CachedMetadataEntity
import com.lofiq.core.model.Song
import com.lofiq.data.artist.ArtistImageProvider
import com.lofiq.data.artist.ResolvedArtistProfile
import com.lofiq.feature.home.discovery.ArtistIdentityNormalizer
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ArtistIdentityAndImageTest {

    private val testDispatcher = StandardTestDispatcher()
    private val dispatchers = object : DispatcherProvider {
        override val main: CoroutineDispatcher = testDispatcher
        override val io: CoroutineDispatcher = testDispatcher
        override val default: CoroutineDispatcher = testDispatcher
        override val unconfined: CoroutineDispatcher = testDispatcher
    }
    private val json = Json { ignoreUnknownKeys = true; isLenient = true; encodeDefaults = true }

    @Test
    fun `extractArtists splits multi-artist collaborations and filters label noise`() {
        val parsed = ArtistIdentityNormalizer.extractArtists("Sushin Shyam, Dabzee feat. Baby Jean - Topic")
        assertEquals(listOf("Sushin Shyam", "Dabzee", "Baby Jean"), parsed)

        val cleaned = ArtistIdentityNormalizer.extractArtists("A. R. Rahman & Sid Sriram (Official Audio)")
        assertEquals(listOf("A.R. Rahman", "Sid Sriram"), cleaned)

        val suppressed = ArtistIdentityNormalizer.extractArtists("T-Series / Unknown Artist / Various Artists")
        assertTrue(suppressed.isEmpty())
    }

    @Test
    fun `canonicalKey deduplicates punctuation and spaced initial variants`() {
        assertEquals(
            ArtistIdentityNormalizer.canonicalKey("A.R. Rahman"),
            ArtistIdentityNormalizer.canonicalKey("A R Rahman")
        )
        assertEquals(
            ArtistIdentityNormalizer.canonicalKey("K. S. Chithra"),
            ArtistIdentityNormalizer.canonicalKey("K.S. Chithra")
        )
        assertEquals(
            ArtistIdentityNormalizer.canonicalTrackIdentity(
                Song(id = "1", title = "Aavesham (Official Video)", artist = "Sushin Shyam", durationSeconds = 200)
            ),
            ArtistIdentityNormalizer.canonicalTrackIdentity(
                Song(id = "2", title = "Aavesham", artist = "Sushin Shyam", durationSeconds = 200)
            )
        )
    }

    @Test
    fun `isLikelyTrackThumbnailUrl rejects YouTube video frames and JioSaavn track crops`() {
        assertTrue(ArtistIdentityNormalizer.isLikelyTrackThumbnailUrl("https://i.ytimg.com/vi/xyz/maxresdefault.jpg"))
        assertTrue(ArtistIdentityNormalizer.isLikelyTrackThumbnailUrl("https://c.saavncdn.com/123/song_500x500.jpg"))
        assertFalse(ArtistIdentityNormalizer.isLikelyTrackThumbnailUrl("https://c.saavncdn.com/artists/Sushin_Shyam_500x500.jpg"))
        assertFalse(ArtistIdentityNormalizer.isLikelyTrackThumbnailUrl("https://cdn-images.dzcdn.net/images/artist/abc/500x500.jpg"))
    }

    @Test
    fun `parseInnerTubeArtistProfile requires verified artist browseId and non-video avatar`() {
        val validJson = json.parseToJsonElement(
            """
            {
              "contents": {
                "tabbedSearchResultsRenderer": {
                  "list": [
                    {
                      "musicResponsiveListItemRenderer": {
                        "navigationEndpoint": { "browseEndpoint": { "browseId": "MPLAUC12345" } },
                        "flexColumns": [
                          {
                            "musicResponsiveListItemFlexColumnRenderer": {
                              "text": { "runs": [ { "text": "Anirudh Ravichander" } ] }
                            }
                          }
                        ],
                        "thumbnail": {
                          "musicThumbnailRenderer": {
                            "thumbnail": {
                              "thumbnails": [
                                { "url": "https://lh3.googleusercontent.com/artist_portrait_xyz=w120-h120-p-l90-rj" }
                              ]
                            }
                          }
                        }
                      }
                    }
                  ]
                }
              }
            }
            """.trimIndent()
        )

        val dao = mockk<MetadataCacheDao>(relaxed = true)
        val provider = ArtistImageProvider(OkHttpClient(), json, dispatchers, dao)
        val result = provider.parseInnerTubeArtistProfile(
            root = validJson,
            expectedArtistName = "Anirudh Ravichander",
            canonicalKey = "anirudh ravichander",
            fallbackId = "artist_anirudh"
        )
        assertNotNull(result)
        assertEquals("MPLAUC12345", result?.canonicalId)
        assertTrue(result?.portraitUrl?.contains("=s500-c-k-c0x00ffffff-no-rj") == true)

        // Video watch/browse item must be rejected cleanly
        val songJson = json.parseToJsonElement(
            """
            {
              "musicResponsiveListItemRenderer": {
                "navigationEndpoint": { "browseEndpoint": { "browseId": "VL_playlist_song" } },
                "flexColumns": [
                  {
                    "musicResponsiveListItemFlexColumnRenderer": {
                      "text": { "runs": [ { "text": "Anirudh Ravichander" } ] }
                    }
                  }
                ],
                "thumbnail": {
                  "musicThumbnailRenderer": {
                    "thumbnail": {
                      "thumbnails": [
                        { "url": "https://i.ytimg.com/vi/abc/hqdefault.jpg" }
                      ]
                    }
                  }
                }
              }
            }
            """.trimIndent()
        )
        assertNull(
            provider.parseInnerTubeArtistProfile(
                root = songJson,
                expectedArtistName = "Anirudh Ravichander",
                canonicalKey = "anirudh ravichander",
                fallbackId = "artist_anirudh"
            )
        )
    }

    @Test
    fun `resolveArtistProfile rejects cached video thumbnails and returns clean blank when unverified`() = runTest(testDispatcher) {
        val dao = mockk<MetadataCacheDao>(relaxed = true)
        val poisonedProfile = ResolvedArtistProfile(
            canonicalKey = "obscure_indie_artist",
            canonicalId = "artist_obscure",
            displayName = "Obscure Indie Artist",
            portraitUrl = "https://i.ytimg.com/vi/poison123/hqdefault.jpg",
            source = "legacy"
        )
        coEvery { dao.get("artist_profile_v2_obscure_indie_artist") } returns CachedMetadataEntity(
            key = "artist_profile_v2_obscure_indie_artist",
            jsonContent = json.encodeToString(poisonedProfile),
            cachedAt = System.currentTimeMillis(),
            expiresAt = System.currentTimeMillis() + 86_400_000L
        )
        val failingClient = OkHttpClient.Builder()
            .addInterceptor { throw java.io.IOException("Offline in unit test") }
            .build()
        val provider = ArtistImageProvider(failingClient, json, dispatchers, dao)

        val resolved = provider.resolveArtistProfile("Obscure Indie Artist")
        assertEquals("", resolved.portraitUrl)
    }
}
