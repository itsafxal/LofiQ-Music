package com.lofiq.resolver

import com.lofiq.core.common.DispatcherProvider
import com.lofiq.core.model.AudioQuality
import com.lofiq.core.model.Song
import com.lofiq.data.jiosaavn.JioSaavnClient
import com.lofiq.data.jiosaavn.JioSaavnSong
import com.lofiq.resolver.core.ResolveRequest
import com.lofiq.resolver.core.ResolutionResult
import com.lofiq.resolver.core.ResolverException
import com.lofiq.resolver.core.StreamValidator
import com.lofiq.resolver.core.TrackIdentityMatcher
import com.lofiq.resolver.providers.JioSaavnProviderAdapter
import com.lofiq.resolver.providers.youtube.YouTubeMetadataProvider
import com.lofiq.resolver.providers.youtube.YouTubeResolver
import com.lofiq.resolver.providers.youtube.YouTubeStreamExtractor
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class Bug1StreamAvailabilityRegressionTest {

    private val testDispatcher = StandardTestDispatcher()
    private val dispatchers = object : DispatcherProvider {
        override val main: CoroutineDispatcher = testDispatcher
        override val io: CoroutineDispatcher = testDispatcher
        override val default: CoroutineDispatcher = testDispatcher
        override val unconfined: CoroutineDispatcher = testDispatcher
    }

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    @Test
    fun `JioSaavn fallback builds clean primary-artist, clean-album, and title-only queries for Home YouTube tracks`() {
        val adapter = JioSaavnProviderAdapter(mockk(relaxed = true), dispatchers)
        val request = ResolveRequest(
            songId = "7Hhg6bXOZnQ",
            songTitle = "Param Sundari",
            artistName = "A.R. Rahman &amp; Shreya Ghoshal",
            albumName = "Mimi (Original Motion Picture Soundtrack)",
            durationSeconds = 201L,
            providerHint = "youtube"
        )

        val queries = adapter.buildSearchQueries(request, userWantsSpecialVersion = false)

        assertTrue("Primary query must use clean first artist", queries[0] == "param sundari A.R. Rahman")
        assertTrue("Clean album query must strip soundtrack noise", queries.contains("param sundari Mimi"))
        assertTrue("Title-only fallback must remain inside budget", queries.contains("param sundari"))
        assertFalse("Must not leak raw HTML entities or '&' into queries", queries.any { it.contains("&amp;") || it.contains("Original Motion Picture Soundtrack") })
    }

    @Test
    fun `JioSaavnProviderAdapter resolves Home Param Sundari via fallback when multi-artist search misses`() = runTest(testDispatcher) {
        val mockClient = mockk<JioSaavnClient>()
        val adapter = JioSaavnProviderAdapter(mockClient, dispatchers)

        val paramSundariMatch = JioSaavnSong(
            id = "ZOKX21tr",
            title = "Param Sundari",
            artist = "A.R. Rahman, Shreya Ghoshal",
            album = "Mimi",
            durationSeconds = 200L,
            has320kbps = true,
            language = "hindi",
            label = "Sony Music"
        )

        coEvery { mockClient.searchSongs(match { it.contains("A.R. Rahman", ignoreCase = true) }, any()) } returns emptyList()
        coEvery { mockClient.searchSongs(match { it.contains("Mimi", ignoreCase = true) }, any()) } returns listOf(paramSundariMatch)
        coEvery { mockClient.searchSongs("param sundari", any()) } returns listOf(paramSundariMatch)
        coEvery { mockClient.resolveStreamUrl(paramSundariMatch, AudioQuality.HIGH) } returns "https://aac.saavncdn.com/875/4f2b1199e17d76cc140cd9741f9e3dae_320.mp4"

        val request = ResolveRequest(
            songId = "7Hhg6bXOZnQ",
            songTitle = "Param Sundari",
            artistName = "A.R. Rahman & Shreya Ghoshal",
            albumName = "Mimi (Original Motion Picture Soundtrack)",
            durationSeconds = 201L,
            providerHint = "youtube"
        )

        val result = adapter.resolve(request)

        assertEquals("jiosaavn", result.providerId)
        assertEquals("Param Sundari", result.resolvedTitle)
        assertEquals(320, result.bitrateKbps)
    }

    @Test
    fun `YouTubeStreamExtractor assigns updated iOS 20_10_4 User-Agent for encoded c=EgVo2aDSNQ streams`() = runTest(testDispatcher) {
        val extractor = YouTubeStreamExtractor(
            httpClient = OkHttpClient(),
            json = json,
            dispatchers = dispatchers
        )

        val playerJson = """
            {
              "playabilityStatus": {"status": "OK"},
              "streamingData": {
                "adaptiveFormats": [
                  {
                    "itag": 251,
                    "url": "https://rr1---sn.googlevideo.com/videoplayback?expire=1900000000&c=EgVo2aDSNQ%3D%3D&mime=audio/webm",
                    "mimeType": "audio/webm; codecs=\"opus\"",
                    "bitrate": 146012,
                    "approxDurationMs": "200241",
                    "audioSampleRate": "48000",
                    "audioChannels": 2
                  }
                ]
              }
            }
        """.trimIndent()

        val (result, error) = extractor.parseInnerTubePlayerResponse(
            videoId = "7Hhg6bXOZnQ",
            jsonStr = playerJson,
            preferredQuality = AudioQuality.HIGH,
            sourceClientTag = "IOS"
        )

        assertEquals(null, error)
        assertNotNull(result)
        assertTrue(result!!.headers["User-Agent"].orEmpty().startsWith("com.google.ios.youtube/20.10.4"))
    }

    @Test
    fun `StreamValidator uses iOS 20_10_4 User-Agent for c=EgVo2aDSNQ CDN URLs`() = runTest(testDispatcher) {
        var capturedUserAgent = ""
        val httpClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                capturedUserAgent = req.header("User-Agent").orEmpty()
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(206)
                    .message("Partial Content")
                    .header("Content-Type", "audio/webm")
                    .body("ok".toResponseBody("audio/webm".toMediaType()))
                    .build()
            }
            .build()

        val validator = StreamValidator(httpClient, dispatchers)
        val ok = validator.validateStream(
            "https://rr1---sn.googlevideo.com/videoplayback?expire=1900000000&c=EgVo2aDSNQ%3D%3D"
        )

        assertTrue(ok)
        assertTrue(capturedUserAgent.startsWith("com.google.ios.youtube/20.10.4"))
    }

    @Test
    fun `YouTubeResolver tries up to 3 candidates when direct ID and first search result fail`() = runTest(testDispatcher) {
        val mockMetadata = mockk<YouTubeMetadataProvider>()
        val mockExtractor = mockk<YouTubeStreamExtractor>()
        val resolver = YouTubeResolver(mockMetadata, mockExtractor)

        val request = ResolveRequest(
            songId = "yt_deadVideo01",
            songTitle = "Param Sundari",
            artistName = "A.R. Rahman & Shreya Ghoshal",
            allowFallback = true
        )

        coEvery { mockExtractor.extractAudioStream(match { it.songId == "deadVideo01" }) } throws
            ResolverException.SourceUnavailable("deadVideo01", "UNPLAYABLE")
        coEvery { mockExtractor.extractAudioStream(match { it.songId == "badCand0002" }) } throws
            ResolverException.SourceUnavailable("badCand0002", "LOGIN_REQUIRED")
        coEvery { mockExtractor.extractAudioStream(match { it.songId == "goodCand003" }) } returns
            ResolutionResult(
                songId = "goodCand003",
                streamUrl = "https://rr2---sn.googlevideo.com/videoplayback?c=EgVo2aDSNQ%3D%3D",
                mimeType = "audio/webm",
                bitrateKbps = 146,
                quality = AudioQuality.HIGH,
                providerId = "youtube"
            )

        coEvery { mockMetadata.searchSongs(any(), any()) } returns listOf(
            Song(id = "badCand0002", title = "Param Sundari", artist = "A.R. Rahman & Shreya Ghoshal", providerId = "youtube"),
            Song(id = "goodCand003", title = "Param Sundari", artist = "A.R. Rahman & Shreya Ghoshal", providerId = "youtube")
        )

        val result = resolver.resolve(request)
        assertEquals("goodCand003", result.songId)
        coVerify(exactly = 1) { mockExtractor.extractAudioStream(match { it.songId == "goodCand003" }) }
    }

    @Test
    fun `TrackIdentityMatcher accepts exact official music video intro gap up to 60s`() {
        val candidate = TrackIdentityMatcher.CandidateTrack(
            providerId = "jiosaavn",
            providerTrackId = "ZOKX21tr",
            title = "Param Sundari",
            artist = "A.R. Rahman, Shreya Ghoshal",
            album = "Mimi",
            durationSeconds = 200L,
            language = "hindi"
        )

        val eval = TrackIdentityMatcher.evaluate(
            requestedTitle = "Param Sundari",
            requestedArtist = "A.R. Rahman & Shreya Ghoshal",
            requestedDurationSec = 255L, // 55s video intro/outro vs clean studio audio
            candidate = candidate
        )

        assertTrue("Exact title + artist video-to-audio fallback within 60s must be accepted", eval.isAccepted)
    }

    @Test
    fun `JioSaavnClient extracts primary artist from more_info artistMap when subtitle is blank`() = runTest(testDispatcher) {
        val sampleJson = """
            {
              "results": [
                {
                  "id": "SP1Hxloz",
                  "title": "Real Life",
                  "subtitle": "",
                  "language": "english",
                  "more_info": {
                    "music": "Stephan Moccio, Jason Quenneville, Abel Tesfaye",
                    "album": "Beauty Behind The Madness",
                    "320kbps": "true",
                    "duration": "225",
                    "encrypted_media_url": "ID2ieOjCrwfgWvL5sXl4B1ImC5QfbsDyUBk/HVMO8C5dEQ9ZJWWRVO9WtZvMsCYoecqiSNDzgycTmNO2gFu9zBw7tS9a8Gtq",
                    "artistMap": {
                      "primary_artists": [
                        { "id": "615155", "name": "The Weeknd", "role": "primary_artists" }
                      ],
                      "featured_artists": []
                    }
                  }
                }
              ]
            }
        """.trimIndent()

        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .header("Content-Type", "application/json")
                    .body(sampleJson.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        val jioClient = JioSaavnClient(client, Json { ignoreUnknownKeys = true }, dispatchers)
        val parsed = jioClient.searchSongs("Real Life The Weeknd", limit = 5)
        assertEquals(1, parsed.size)
        assertTrue(parsed.first().artist.contains("The Weeknd"))
    }
}
