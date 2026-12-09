package com.lofiq.data.download

import android.content.Context
import com.lofiq.core.common.ConnectivityState
import com.lofiq.core.common.DispatcherProvider
import com.lofiq.core.common.NetworkQualityMonitor
import com.lofiq.core.database.dao.FavoriteDao
import com.lofiq.core.database.dao.SongDao
import com.lofiq.core.database.entities.SongEntity
import com.lofiq.core.datastore.LofiQPreferences
import com.lofiq.core.model.AudioQuality
import com.lofiq.core.model.Song
import com.lofiq.resolver.core.ResolutionResult
import com.lofiq.resolver.manager.ResolverManager
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.util.concurrent.Executors
import kotlin.math.sin

class Mp3DownloadTranscodeTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `PureJavaMp3Encoder encodes 44100Hz and 48000Hz PCM into valid ID3-tagged MP3 files`() {
        for ((sampleRate, channels, isFloat) in listOf(
            Triple(44_100, 2, false),
            Triple(48_000, 2, true),
            Triple(44_100, 1, false)
        )) {
            val outFile = tempFolder.newFile("test_${sampleRate}_${channels}_$isFloat.mp3")
            val durationSamples = sampleRate / 2
            val bytesPerSample = if (isFloat) 4 else 2
            val pcmBuf = ByteBuffer.allocate(durationSamples * channels * bytesPerSample).order(ByteOrder.LITTLE_ENDIAN)

            for (i in 0 until durationSamples) {
                val sampleFloat = (0.4 * sin(2.0 * Math.PI * 440.0 * i / sampleRate)).toFloat()
                val sampleShort = (sampleFloat * 32767.0f).toInt().toShort()
                repeat(channels) {
                    if (isFloat) pcmBuf.putFloat(sampleFloat) else pcmBuf.putShort(sampleShort)
                }
            }
            pcmBuf.flip()

            outFile.outputStream().use { fos ->
                PureJavaMp3Encoder(
                    inputSampleRate = sampleRate,
                    inputChannels = channels,
                    targetBitrateKbps = 256
                ).use { encoder ->
                    encoder.encodePcmStream(
                        pcmBuffer = pcmBuf,
                        byteCount = pcmBuf.remaining(),
                        sourceChannels = channels,
                        isFloatPcm = isFloat,
                        outputStream = fos
                    )
                    encoder.flushTo(fos)
                }
            }

            assertTrue(
                "Encoded MP3 must exceed minimum audio threshold",
                outFile.length() > AudioContainerIntegrityValidator.MIN_VALID_AUDIO_BYTES
            )

            val rawIntegrity = AudioContainerIntegrityValidator.verifyFile(
                file = outFile,
                expectedBytes = -1L,
                expectedContainer = AudioContainerIntegrityValidator.AudioContainer.MP3,
                trackPresenceVerifier = { true }
            )
            assertTrue("Raw MP3 frame header must be recognized: ${rawIntegrity.message}", rawIntegrity.isValid)
            assertEquals(AudioContainerIntegrityValidator.AudioContainer.MP3, rawIntegrity.container)

            val tagged = AudioTagEmbedder.embedMetadata(
                audioFile = outFile,
                title = "Midnight Rain",
                artist = "LofiQ Studio",
                album = "LofiQ Originals",
                rawArtworkBytes = null
            )
            assertTrue("ID3v2 tagging must succeed on generated MP3", tagged)

            val header = outFile.inputStream().use { inp -> ByteArray(3).also { inp.read(it) } }
            assertEquals("ID3", String(header))
        }
    }

    @Test
    fun `resolveTargetMp3BitrateKbps selects expected MP3 bitrates across qualities`() {
        assertEquals(320, Mp3AudioTranscoder.resolveTargetMp3BitrateKbps(AudioQuality.HIGH, 320))
        assertEquals(256, Mp3AudioTranscoder.resolveTargetMp3BitrateKbps(AudioQuality.HIGH, 160))
        assertEquals(192, Mp3AudioTranscoder.resolveTargetMp3BitrateKbps(AudioQuality.STANDARD, 192))
        assertEquals(128, Mp3AudioTranscoder.resolveTargetMp3BitrateKbps(AudioQuality.DATA_SAVER, 320))
    }

    @Test
    fun `TrackDownloadManager converts non-MP3 download streams into tagged MP3 files across providers`() = runBlocking {
        val webmHeader = byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte())
        val fakeWebmPayload = ByteArrayOutputStream().apply {
            write(webmHeader)
            write(ByteArray(32 * 1024) { 0x22 })
        }.toByteArray()

        val socket = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        val executor = Executors.newSingleThreadExecutor()
        executor.execute {
            while (!socket.isClosed) {
                try {
                    val client = socket.accept()
                    client.use { conn ->
                        val reader = BufferedReader(InputStreamReader(conn.getInputStream(), StandardCharsets.US_ASCII))
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                        }
                        val out = conn.getOutputStream()
                        val hdr = "HTTP/1.1 200 OK\r\nContent-Type: audio/webm\r\nContent-Length: ${fakeWebmPayload.size}\r\nConnection: close\r\n\r\n"
                        out.write(hdr.toByteArray(StandardCharsets.US_ASCII))
                        out.write(fakeWebmPayload)
                        out.flush()
                    }
                } catch (_: Exception) {
                    // Socket closed
                }
            }
        }

        try {
            val baseUrl = "http://127.0.0.1:${socket.localPort}"
            val appFilesDir = tempFolder.newFolder("files_${System.nanoTime()}")
            val cacheDir = tempFolder.newFolder("cache_${System.nanoTime()}")
            val metaDir = File(appFilesDir, "downloads_meta")
            val partialDir = File(appFilesDir, "partial_downloads")
            val insertedEntity = slot<SongEntity>()

            val context = mockk<Context>(relaxed = true) {
                every { filesDir } returns appFilesDir
                every { this@mockk.cacheDir } returns cacheDir
                every { getExternalFilesDir(any()) } returns null
            }
            val songDao = mockk<SongDao>(relaxed = true) {
                coEvery { getById(any()) } returns null
                coEvery { insertOrUpdate(capture(insertedEntity)) } returns Unit
                coEvery { getDownloadsSync() } returns emptyList()
            }
            val resolverManager = mockk<ResolverManager> {
                coEvery { resolve(any()) } returns ResolutionResult(
                    songId = "yt_abc123",
                    streamUrl = "$baseUrl/stream.webm",
                    mimeType = "audio/webm",
                    codec = "opus",
                    bitrateKbps = 160,
                    quality = AudioQuality.HIGH,
                    providerId = "youtube"
                )
            }
            val prefs = mockk<LofiQPreferences>(relaxed = true) {
                every { downloadQuality } returns MutableStateFlow(AudioQuality.HIGH)
                every { downloadWifiOnly } returns MutableStateFlow(false)
                every { downloadSafTreeUri } returns MutableStateFlow(null)
                every { downloadAutoResume } returns MutableStateFlow(true)
            }
            val netMonitor = mockk<NetworkQualityMonitor>(relaxed = true) {
                every { connectivityState } returns MutableStateFlow(ConnectivityState())
            }
            val testDispatchers = object : DispatcherProvider {
                override val main: CoroutineDispatcher = Dispatchers.Unconfined
                override val io: CoroutineDispatcher = Dispatchers.IO
                override val default: CoroutineDispatcher = Dispatchers.Default
                override val unconfined: CoroutineDispatcher = Dispatchers.Unconfined
            }

            val manager = TrackDownloadManager(
                context = context,
                resolverManager = resolverManager,
                songDao = songDao,
                favoriteDao = mockk<FavoriteDao>(relaxed = true) { coEvery { isFavorite(any()) } returns false },
                okHttpClient = OkHttpClient(),
                dispatchers = testDispatchers,
                networkQualityMonitor = netMonitor,
                notificationHelper = mockk(relaxed = true),
                databaseHealthTracker = null,
                preferences = prefs
            )
            manager.configureForTest(
                metaDir = metaDir,
                partialDir = partialDir,
                allowLoopbackHttp = true,
                enableWorkManagerScheduling = false,
                enableMediaExtractorCheck = false,
                enableMp3Conversion = true
            )
            manager.mp3Transcoder = { src, dst, bitrateKbps, _, onProgress ->
                assertTrue(src.exists())
                onProgress(0.5f)
                val samples = ByteBuffer.allocate(22050 * 2 * 2).order(ByteOrder.LITTLE_ENDIAN)
                for (i in 0 until 22050) {
                    val v = (sin(2.0 * Math.PI * 440.0 * i / 44100.0) * 12000).toInt().toShort()
                    samples.putShort(v)
                    samples.putShort(v)
                }
                samples.flip()
                dst.outputStream().use { fos ->
                    PureJavaMp3Encoder(44100, 2, bitrateKbps).use { enc ->
                        enc.encodePcmStream(samples, samples.remaining(), 2, false, fos)
                        enc.flushTo(fos)
                    }
                }
                onProgress(1f)
                Mp3AudioTranscoder.TranscodeResult(true, dst, bitrateKbps)
            }

            val song = Song(
                id = "yt_abc123",
                title = "Midnight Rain",
                artist = "LofiQ Artist",
                album = "Midnight",
                durationSeconds = 180,
                providerId = "youtube"
            )
            manager.downloadSong(song, saveToPublicStorage = false)

            val deadline = System.currentTimeMillis() + 10_000L
            var finalInfo = manager.downloads.value["yt_abc123"]
            while (System.currentTimeMillis() < deadline &&
                finalInfo?.state != DownloadState.COMPLETED &&
                finalInfo?.state != DownloadState.FAILED
            ) {
                kotlinx.coroutines.delay(50L)
                finalInfo = manager.downloads.value["yt_abc123"]
            }

            assertNotNull(finalInfo)
            assertEquals("Expected completed MP3 download, got $finalInfo", DownloadState.COMPLETED, finalInfo?.state)
            assertEquals("mp3", finalInfo?.deliveredContainerExt)
            val savedPath = finalInfo?.localFilePath.orEmpty()
            assertTrue("Saved file must end with .mp3 (was $savedPath)", savedPath.endsWith(".mp3"))
            assertFalse("Must never save .webm video container", savedPath.endsWith(".webm"))
            assertTrue("Saved MP3 file must exist on disk", File(savedPath).exists())
            assertEquals(savedPath, insertedEntity.captured.sourceUrl)
        } finally {
            runCatching { socket.close() }
            executor.shutdownNow()
        }
    }

    @Test
    fun `downloadSongs batch-enqueues playlists deduplicating local tracks and bounds concurrency to MAX_CONCURRENT_DOWNLOADS`() = runBlocking {
        val fakePayload = ByteArrayOutputStream().apply {
            write(byteArrayOf(0x00, 0x00, 0x00, 0x18))
            write("ftypM4A ".toByteArray(StandardCharsets.US_ASCII))
            write(ByteArray(24 * 1024) { 0x11 })
        }.toByteArray()

        val activeConcurrent = java.util.concurrent.atomic.AtomicInteger(0)
        val peakConcurrent = java.util.concurrent.atomic.AtomicInteger(0)
        val socket = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        val executor = Executors.newCachedThreadPool()
        executor.execute {
            while (!socket.isClosed) {
                try {
                    val client = socket.accept()
                    executor.execute {
                        client.use { conn ->
                            val cur = activeConcurrent.incrementAndGet()
                            peakConcurrent.updateAndGet { prev -> maxOf(prev, cur) }
                            try {
                                val reader = BufferedReader(InputStreamReader(conn.getInputStream(), StandardCharsets.US_ASCII))
                                while (true) {
                                    val line = reader.readLine() ?: break
                                    if (line.isEmpty()) break
                                }
                                Thread.sleep(60L)
                                val out = conn.getOutputStream()
                                val hdr = "HTTP/1.1 200 OK\r\nContent-Type: audio/mp4\r\nContent-Length: ${fakePayload.size}\r\nConnection: close\r\n\r\n"
                                out.write(hdr.toByteArray(StandardCharsets.US_ASCII))
                                out.write(fakePayload)
                                out.flush()
                            } finally {
                                activeConcurrent.decrementAndGet()
                            }
                        }
                    }
                } catch (_: Exception) {
                    // Socket closed
                }
            }
        }

        try {
            val baseUrl = "http://127.0.0.1:${socket.localPort}"
            val appFilesDir = tempFolder.newFolder("batch_files_${System.nanoTime()}")
            val cacheDir = tempFolder.newFolder("batch_cache_${System.nanoTime()}")
            val metaDir = File(appFilesDir, "downloads_meta")
            val partialDir = File(appFilesDir, "partial_downloads")

            val context = mockk<Context>(relaxed = true) {
                every { filesDir } returns appFilesDir
                every { this@mockk.cacheDir } returns cacheDir
                every { getExternalFilesDir(any()) } returns null
            }
            val songDao = mockk<SongDao>(relaxed = true) {
                coEvery { getById(any()) } returns null
                coEvery { insertOrUpdate(any()) } returns Unit
                coEvery { getDownloadsSync() } returns emptyList()
            }
            val resolverManager = mockk<ResolverManager> {
                coEvery { resolve(any()) } answers {
                    val req = firstArg<com.lofiq.resolver.core.ResolveRequest>()
                    ResolutionResult(
                        songId = req.songId,
                        streamUrl = "$baseUrl/${req.songId}.m4a",
                        mimeType = "audio/mp4",
                        codec = "aac",
                        bitrateKbps = 320,
                        quality = AudioQuality.HIGH,
                        providerId = "jiosaavn"
                    )
                }
            }
            val prefs = mockk<LofiQPreferences>(relaxed = true) {
                every { downloadQuality } returns MutableStateFlow(AudioQuality.HIGH)
                every { downloadWifiOnly } returns MutableStateFlow(false)
                every { downloadSafTreeUri } returns MutableStateFlow(null)
                every { downloadAutoResume } returns MutableStateFlow(true)
            }
            val netMonitor = mockk<NetworkQualityMonitor>(relaxed = true) {
                every { connectivityState } returns MutableStateFlow(ConnectivityState())
            }
            val testDispatchers = object : DispatcherProvider {
                override val main: CoroutineDispatcher = Dispatchers.Unconfined
                override val io: CoroutineDispatcher = Dispatchers.IO
                override val default: CoroutineDispatcher = Dispatchers.Default
                override val unconfined: CoroutineDispatcher = Dispatchers.Unconfined
            }

            val manager = TrackDownloadManager(
                context = context,
                resolverManager = resolverManager,
                songDao = songDao,
                favoriteDao = mockk<FavoriteDao>(relaxed = true) { coEvery { isFavorite(any()) } returns false },
                okHttpClient = OkHttpClient(),
                dispatchers = testDispatchers,
                networkQualityMonitor = netMonitor,
                notificationHelper = mockk(relaxed = true),
                databaseHealthTracker = null,
                preferences = prefs
            )
            manager.configureForTest(
                metaDir = metaDir,
                partialDir = partialDir,
                allowLoopbackHttp = true,
                enableWorkManagerScheduling = false,
                enableMediaExtractorCheck = false,
                enableMp3Conversion = true
            )
            manager.mp3Transcoder = { src, dst, bitrateKbps, _, _ ->
                assertTrue(src.exists())
                val samples = ByteBuffer.allocate(16000 * 2 * 2).order(ByteOrder.LITTLE_ENDIAN)
                for (i in 0 until 16000) {
                    val v = (sin(2.0 * Math.PI * 440.0 * i / 44100.0) * 10000).toInt().toShort()
                    samples.putShort(v)
                    samples.putShort(v)
                }
                samples.flip()
                dst.outputStream().use { fos ->
                    PureJavaMp3Encoder(44100, 2, bitrateKbps).use { enc ->
                        enc.encodePcmStream(samples, samples.remaining(), 2, false, fos)
                        enc.flushTo(fos)
                    }
                }
                Mp3AudioTranscoder.TranscodeResult(true, dst, bitrateKbps)
            }

            val playlistSongs = listOf(
                Song(id = "pl_1", title = "Track One", artist = "Artist A", providerId = "jiosaavn"),
                Song(id = "pl_2", title = "Track Two", artist = "Artist B", providerId = "jiosaavn"),
                Song(id = "pl_3", title = "Track Three", artist = "Artist C", providerId = "youtube"),
                Song(id = "pl_2", title = "Track Two Duplicate", artist = "Artist B", providerId = "jiosaavn"),
                Song(id = "local_1", title = "Local Track", artist = "Device", providerId = "local")
            )

            var enqueueResult: BulkDownloadResult? = null
            manager.downloadSongs(playlistSongs, saveToPublicStorage = false) { res ->
                enqueueResult = res
            }

            val deadline = System.currentTimeMillis() + 15_000L
            while (System.currentTimeMillis() < deadline &&
                listOf("pl_1", "pl_2", "pl_3").any { id -> manager.downloads.value[id]?.state != DownloadState.COMPLETED }
            ) {
                kotlinx.coroutines.delay(50L)
            }

            assertNotNull(enqueueResult)
            assertEquals(4, enqueueResult?.totalRequested) // distinctBy(id) removes duplicate pl_2
            assertEquals(3, enqueueResult?.enqueuedCount) // skips local_1
            assertEquals(1, enqueueResult?.skippedActiveOrLocalCount)
            assertTrue("Concurrency must never exceed MAX_CONCURRENT_DOWNLOADS", peakConcurrent.get() <= TrackDownloadManager.MAX_CONCURRENT_DOWNLOADS)

            for (id in listOf("pl_1", "pl_2", "pl_3")) {
                val info = manager.downloads.value[id]
                assertEquals(DownloadState.COMPLETED, info?.state)
                assertEquals("mp3", info?.deliveredContainerExt)
                assertTrue(info?.localFilePath?.endsWith(".mp3") == true)
            }
        } finally {
            runCatching { socket.close() }
            executor.shutdownNow()
        }
    }
}
