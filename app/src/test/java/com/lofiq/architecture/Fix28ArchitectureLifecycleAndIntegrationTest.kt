package com.lofiq.architecture

import android.content.Context
import android.net.ConnectivityManager
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import com.lofiq.core.audio.dsp.DspRenderConfig
import com.lofiq.core.audio.dsp.LofiQDspAudioProcessor
import com.lofiq.core.audio.dsp.ReplayGainParser
import com.lofiq.core.common.DispatcherProvider
import com.lofiq.core.common.NetworkQualityMonitor
import com.lofiq.core.database.dao.MetadataCacheDao
import com.lofiq.core.database.entities.CachedMetadataEntity
import com.lofiq.core.model.Song
import com.lofiq.core.update.AppUpdateManager
import com.lofiq.data.download.HttpRangeTransferEngine
import com.lofiq.data.repository.HomeFeedCacheManager
import com.lofiq.resolver.cache.ResolutionCache
import com.lofiq.resolver.core.ResolutionResult
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

class Fix28ArchitectureLifecycleAndIntegrationTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val testDispatchers = object : DispatcherProvider {
        override val main: CoroutineDispatcher = Dispatchers.Unconfined
        override val io: CoroutineDispatcher = Dispatchers.IO
        override val default: CoroutineDispatcher = Dispatchers.Default
        override val unconfined: CoroutineDispatcher = Dispatchers.Unconfined
    }

    @Test
    fun `ReplayGainParser prefers RFC 7845 R128 tags over REPLAYGAIN on dual-tagged Opus streams`() {
        val dualTagged = ReplayGainParser.parseFromTagMap(
            mapOf(
                "R128_TRACK_GAIN" to "-1280", // -5.0 dB vs -23 LUFS => 0.0 dB vs -18 LUFS
                "REPLAYGAIN_TRACK_GAIN" to "-8.50 dB",
                "R128_ALBUM_GAIN" to "-768", // -3.0 dB vs -23 LUFS => +2.0 dB vs -18 LUFS
                "REPLAYGAIN_ALBUM_GAIN" to "-6.00 dB"
            )
        )
        assertNotNull(dualTagged)
        assertTrue(dualTagged!!.isR128Source)
        assertEquals(0.0f, dualTagged.trackGainDb!!, 0.01f)
        assertEquals(2.0f, dualTagged.albumGainDb!!, 0.01f)

        val standardRg = ReplayGainParser.parseFromTagMap(
            mapOf("REPLAYGAIN_TRACK_GAIN" to "-4.25 dB")
        )
        assertNotNull(standardRg)
        assertFalse(standardRg!!.isR128Source)
        assertEquals(-4.25f, standardRg.trackGainDb!!, 0.01f)
    }

    @Test
    fun `LofiQDspAudioProcessor detects limiter activation once per buffer without corrupting unity gain`() {
        val processor = LofiQDspAudioProcessor("SlotA")
        processor.configure(AudioProcessor.AudioFormat(48_000, 2, C.ENCODING_PCM_FLOAT))
        processor.flush()
        processor.updateConfig(
            DspRenderConfig(
                isEqEnabled = true,
                applySoftwareEqAndEffects = true,
                preampDb = 6.0f,
                limiterEnabled = true
            )
        )

        val frameCount = 1024
        val buf = ByteBuffer.allocateDirect(frameCount * 2 * 4).order(ByteOrder.LITTLE_ENDIAN)
        repeat(frameCount * 2) {
            buf.putFloat(0.75f) // +6 dB pushes well over 0.90f limiter knee once 12ms slew settles
        }
        buf.flip()

        processor.queueInput(buf)
        val out = processor.output
        assertEquals(frameCount * 2 * 4, out.remaining())
        assertTrue("Expected limiter trigger flag after over-knee buffer", processor.wasLimiterTriggeredRecently())
        while (out.hasRemaining()) {
            val sample = out.order(ByteOrder.LITTLE_ENDIAN).getFloat()
            assertTrue("Sample must stay safely limited <= 1.0f, got $sample", sample <= 1.0f && !sample.isNaN())
        }
    }

    @Test
    fun `HomeFeedCacheManager loadSingleShelfFromDisk strictly bounds MAX_CACHED_SHELVES`() = runBlocking {
        val json = Json { ignoreUnknownKeys = true }
        val dao = mockk<MetadataCacheDao>(relaxed = true)
        coEvery { dao.get(any()) } answers {
            val dbKey = firstArg<String>()
            val shelfId = dbKey.removePrefix("home_feed_shelf_v2_")
            val songs = listOf(
                Song(
                    id = "song_$shelfId",
                    title = "Track $shelfId",
                    artist = "Artist",
                    album = "Album",
                    durationSeconds = 180,
                    artworkUrl = "",
                    highResArtworkUrl = "",
                    sourceUrl = "",
                    providerId = "youtube"
                )
            )
            CachedMetadataEntity(
                key = dbKey,
                jsonContent = json.encodeToString(songs),
                cachedAt = System.currentTimeMillis(),
                expiresAt = System.currentTimeMillis() + 60_000L
            )
        }

        val manager = HomeFeedCacheManager(dao, json, testDispatchers)
        val totalToLoad = HomeFeedCacheManager.MAX_CACHED_SHELVES + 12
        for (i in 1..totalToLoad) {
            val loaded = manager.loadSingleShelfFromDisk("custom_shelf_$i")
            assertNotNull(loaded)
        }

        assertTrue(
            "In-memory shelves must never exceed MAX_CACHED_SHELVES (${HomeFeedCacheManager.MAX_CACHED_SHELVES}), got ${manager.getMemoryCachedShelves().size}",
            manager.getMemoryCachedShelves().size <= HomeFeedCacheManager.MAX_CACHED_SHELVES
        )
    }

    @Test
    fun `ResolutionCache rejects expired disk entries and triggers periodic expiry pruning`() = runBlocking {
        val json = Json { ignoreUnknownKeys = true }
        val expiredEntity = CachedMetadataEntity(
            key = "res_v6_expired_track",
            jsonContent = json.encodeToString(
                ResolutionResult(
                    songId = "expired_track",
                    streamUrl = "https://example.com/old.m4a",
                    mimeType = "audio/mp4",
                    bitrateKbps = 256,
                    providerId = "youtube",
                    expiryEpochMs = System.currentTimeMillis() - 10_000L
                )
            ),
            cachedAt = System.currentTimeMillis() - 100_000L,
            expiresAt = System.currentTimeMillis() - 10_000L
        )
        val dao = mockk<MetadataCacheDao>(relaxed = true)
        coEvery { dao.get("res_v6_expired_track") } returns expiredEntity
        val cache = ResolutionCache(dao, json, testDispatchers)

        assertNull(cache.get("expired_track"))
        coVerify(atLeast = 1) { dao.delete("res_v6_expired_track") }

        cache.put(
            "fresh_track",
            ResolutionResult(
                songId = "fresh_track",
                streamUrl = "https://example.com/fresh.m4a",
                mimeType = "audio/mp4",
                bitrateKbps = 256,
                providerId = "youtube",
                expiryEpochMs = System.currentTimeMillis() + 3_600_000L
            )
        )
        coVerify(atLeast = 1) { dao.deleteExpired(any()) }
    }

    @Test
    fun `AppUpdateManager cleanly closes HTTP error responses without leaking connections`() = runBlocking {
        val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val acceptThread = thread(isDaemon = true) {
            runCatching {
                while (!server.isClosed) {
                    val client = server.accept()
                    val body = """{"error":"not found"}"""
                    val resp = (
                        "HTTP/1.1 500 Internal Server Error\r\n" +
                            "Content-Type: application/json\r\n" +
                            "Content-Length: ${body.toByteArray(StandardCharsets.UTF_8).size}\r\n" +
                            "Connection: close\r\n" +
                            "\r\n" +
                            body
                        ).toByteArray(StandardCharsets.US_ASCII)
                    client.getOutputStream().use {
                        it.write(resp)
                        it.flush()
                    }
                    client.close()
                }
            }
        }
        try {
            val client = OkHttpClient.Builder()
                .connectTimeout(3, TimeUnit.SECONDS)
                .readTimeout(3, TimeUnit.SECONDS)
                .build()
            val mgr = AppUpdateManager(client)
            val ep = com.lofiq.core.update.UpdateEndpoint(
                type = com.lofiq.core.update.EndpointType.PRIMARY,
                metadataUrl = "http://127.0.0.1:${server.localPort}/version.json",
                defaultApkUrl = "http://127.0.0.1:${server.localPort}/LofiQ.apk"
            )
            val result = mgr.fetchMetadataFromEndpoint(ep, 74, "1.2.1")
            assertTrue(result.isFailure)
            client.connectionPool.evictAll()
            assertEquals(0, client.connectionPool.connectionCount())
        } finally {
            runCatching { server.close() }
            runCatching { acceptThread.join(1000L) }
        }
    }

    @Test
    fun `HttpRangeTransferEngine cancels blocked socket read immediately via onCallCreated hook`() = runBlocking {
        val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val acceptThread = thread(isDaemon = true) {
            runCatching {
                val client = server.accept()
                val hdr = (
                    "HTTP/1.1 200 OK\r\n" +
                        "Content-Type: audio/mp4\r\n" +
                        "Content-Length: 1000000\r\n" +
                        "\r\n"
                    ).toByteArray(StandardCharsets.US_ASCII)
                client.getOutputStream().write(hdr)
                client.getOutputStream().write(ByteArray(512))
                client.getOutputStream().flush()
                // Hold socket open silently until client aborts
                Thread.sleep(5_000L)
                client.close()
            }
        }
        try {
            val client = OkHttpClient.Builder()
                .connectTimeout(3, TimeUnit.SECONDS)
                .readTimeout(10, TimeUnit.SECONDS)
                .build()
            val engine = HttpRangeTransferEngine(client, allowLoopbackHttpForTest = true)
            val partFile = File(tempFolder.root, "cancel_test.part")
            val callRef = AtomicReference<Call?>(null)
            val cancelRequested = AtomicBoolean(false)

            val deferred = async(Dispatchers.IO) {
                engine.transferToPartialFile(
                    url = "http://127.0.0.1:${server.localPort}/stalled.m4a",
                    headers = emptyMap(),
                    partialFile = partFile,
                    isPauseRequested = { false },
                    isCancelRequested = { cancelRequested.get() },
                    onCallCreated = { call -> callRef.set(call) }
                )
            }

            // Wait briefly for socket read to enter, then trigger cancel hook
            var waited = 0
            while (callRef.get() == null && waited < 40) {
                delay(25L)
                waited++
            }
            delay(50L)
            cancelRequested.set(true)
            callRef.get()?.cancel()

            val result = deferred.await()
            assertTrue(
                "Expected fast Cancelled or NetworkOrIoError when socket aborted, got $result",
                result is HttpRangeTransferEngine.TransferResult.Cancelled ||
                    result is HttpRangeTransferEngine.TransferResult.NetworkOrIoError
            )
        } finally {
            runCatching { server.close() }
            runCatching { acceptThread.join(1000L) }
        }
    }

    @Test
    fun `NetworkQualityMonitor release unregisters callback idempotently without crashing`() {
        val cm = mockk<ConnectivityManager>(relaxed = true)
        val ctx = mockk<Context>(relaxed = true) {
            every { getSystemService(Context.CONNECTIVITY_SERVICE) } returns cm
        }
        val monitor = NetworkQualityMonitor(ctx)
        monitor.release()
        monitor.release() // Idempotent second call must safely no-op
    }
}
