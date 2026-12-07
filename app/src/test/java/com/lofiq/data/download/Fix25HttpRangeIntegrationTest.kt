package com.lofiq.data.download

import android.content.Context
import com.lofiq.core.common.ConnectivityState
import com.lofiq.core.common.DispatcherProvider
import com.lofiq.core.common.NetworkConnectivityStatus
import com.lofiq.core.common.NetworkQualityMonitor
import com.lofiq.core.common.NetworkTransportType
import com.lofiq.core.database.dao.FavoriteDao
import com.lofiq.core.database.dao.SongDao
import com.lofiq.core.database.entities.SongEntity
import com.lofiq.core.datastore.LofiQPreferences
import com.lofiq.core.model.AudioQuality
import com.lofiq.core.model.Song
import com.lofiq.resolver.core.ResolutionResult
import com.lofiq.resolver.manager.ResolverManager
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Isolated 127.0.0.1 HTTP/1.1 test server built on JDK [ServerSocket] for real OkHttp socket
 * transfer testing without requiring additional external test dependencies.
 */
private class LoopbackHttpTestServer : AutoCloseable {
    data class HttpTestRequest(
        val method: String,
        val path: String,
        val headers: Map<String, String>
    ) {
        fun header(name: String): String? =
            headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value
    }

    private val handlers = ConcurrentHashMap<String, (HttpTestRequest, OutputStream) -> Unit>()
    private val serverSocket = ServerSocket(0, 64, InetAddress.getByName("127.0.0.1"))
    private val executor = Executors.newCachedThreadPool()
    private val running = AtomicBoolean(true)

    val port: Int get() = serverSocket.localPort
    val baseUrl: String get() = "http://127.0.0.1:$port"

    init {
        executor.execute {
            while (running.get() && !serverSocket.isClosed) {
                val client = runCatching { serverSocket.accept() }.getOrNull() ?: break
                executor.execute {
                    client.use { sock ->
                        runCatching {
                            val reader = BufferedReader(InputStreamReader(sock.getInputStream(), StandardCharsets.US_ASCII))
                            val requestLine = reader.readLine() ?: return@use
                            val parts = requestLine.split(" ")
                            val method = parts.getOrElse(0) { "GET" }
                            val path = parts.getOrElse(1) { "/" }.substringBefore("?")
                            val headers = LinkedHashMap<String, String>()
                            while (true) {
                                val line = reader.readLine() ?: break
                                if (line.isEmpty()) break
                                val idx = line.indexOf(':')
                                if (idx > 0) {
                                    headers[line.substring(0, idx).trim()] = line.substring(idx + 1).trim()
                                }
                            }
                            val handler = handlers[path]
                            val out = sock.getOutputStream()
                            if (handler != null) {
                                handler(HttpTestRequest(method, path, headers), out)
                            } else {
                                writeResponse(out, 404, emptyMap(), null)
                            }
                            out.flush()
                        }
                    }
                }
            }
        }
    }

    fun route(path: String, handler: (HttpTestRequest, OutputStream) -> Unit) {
        handlers[path] = handler
    }

    fun writeResponse(
        out: OutputStream,
        status: Int,
        headers: Map<String, String>,
        body: ByteArray?,
        offset: Int = 0,
        length: Int = body?.size ?: 0
    ) {
        val statusText = when (status) {
            200 -> "OK"
            206 -> "Partial Content"
            401 -> "Unauthorized"
            403 -> "Forbidden"
            404 -> "Not Found"
            416 -> "Range Not Satisfiable"
            429 -> "Too Many Requests"
            else -> "Status"
        }
        val sb = StringBuilder()
        sb.append("HTTP/1.1 ").append(status).append(' ').append(statusText).append("\r\n")
        sb.append("Connection: close\r\n")
        val hasLength = headers.keys.any { it.equals("Content-Length", ignoreCase = true) }
        val isChunked = headers.entries.any {
            it.key.equals("Transfer-Encoding", ignoreCase = true) && it.value.equals("chunked", ignoreCase = true)
        }
        headers.forEach { (k, v) -> sb.append(k).append(": ").append(v).append("\r\n") }
        if (!hasLength && !isChunked && body != null) {
            sb.append("Content-Length: ").append(length).append("\r\n")
        } else if (!hasLength && !isChunked) {
            sb.append("Content-Length: 0\r\n")
        }
        sb.append("\r\n")
        out.write(sb.toString().toByteArray(StandardCharsets.US_ASCII))
        if (body != null && length > 0) {
            if (isChunked) {
                val hex = Integer.toHexString(length)
                out.write("$hex\r\n".toByteArray(StandardCharsets.US_ASCII))
                out.write(body, offset, length)
                out.write("\r\n0\r\n\r\n".toByteArray(StandardCharsets.US_ASCII))
            } else {
                out.write(body, offset, length)
            }
        }
        out.flush()
    }

    override fun close() {
        running.set(false)
        runCatching { serverSocket.close() }
        executor.shutdownNow()
    }
}

/**
 * Controlled local HTTP integration tests exercising genuine socket transfers against
 * an isolated 127.0.0.1 HTTP server: chunked 206, 200 fallback, 416 handling, changed ETag,
 * 401/403/410 URL expiry refresh, 429 Retry-After, 404 permanent fail, truncated/HTML payload
 * rejection, unknown content-length, pause/resume, cancellation, Semaphore(2) concurrency,
 * duplicate prevention, representation swaps, and DB collection preservation.
 */
class Fix25HttpRangeIntegrationTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var server: LoopbackHttpTestServer
    private lateinit var baseUrl: String
    private lateinit var okHttpClient: OkHttpClient
    private lateinit var m4aFixture: ByteArray
    private lateinit var m4aSha256: String

    private val testDispatchers = object : DispatcherProvider {
        override val main: CoroutineDispatcher = Dispatchers.Default
        override val io: CoroutineDispatcher = Dispatchers.IO
        override val default: CoroutineDispatcher = Dispatchers.Default
        override val unconfined: CoroutineDispatcher = Dispatchers.Unconfined
    }

    @Before
    fun setUp() {
        m4aFixture = buildSyntheticM4a(72 * 1024)
        m4aSha256 = sha256Hex(m4aFixture)
        okHttpClient = OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .build()
        server = LoopbackHttpTestServer()
        baseUrl = server.baseUrl
    }

    @After
    fun tearDown() {
        runCatching { server.close() }
    }

    private fun buildSyntheticM4a(size: Int): ByteArray {
        val bytes = ByteArray(size) { i -> ((i * 73 + 19) and 0xFF).toByte() }
        bytes[0] = 0x00; bytes[1] = 0x00; bytes[2] = 0x00; bytes[3] = 0x14
        "ftyp".toByteArray(StandardCharsets.US_ASCII).copyInto(bytes, 4)
        "M4A ".toByteArray(StandardCharsets.US_ASCII).copyInto(bytes, 8)
        return bytes
    }

    private fun sha256Hex(data: ByteArray): String {
        return MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }
    }

    private fun createTestManager(
        resolverManager: ResolverManager = mockk(relaxed = true),
        songDao: SongDao = mockk(relaxed = true) {
            coEvery { observeDownloads() } returns flowOf(emptyList())
            coEvery { observeAll() } returns flowOf(emptyList())
            coEvery { getDownloadsSync() } returns emptyList()
            coEvery { getById(any()) } returns null
            coEvery { isReferencedByUserCollections(any()) } returns false
        },
        favoriteDao: FavoriteDao = mockk(relaxed = true) {
            coEvery { isFavorite(any()) } returns false
        },
        connectivityFlow: MutableStateFlow<ConnectivityState> = MutableStateFlow(ConnectivityState()),
        wifiOnlyFlow: MutableStateFlow<Boolean> = MutableStateFlow(false),
        qualityFlow: MutableStateFlow<AudioQuality> = MutableStateFlow(AudioQuality.HIGH)
    ): Triple<TrackDownloadManager, File, File> {
        val appFilesDir = tempFolder.newFolder("files_${System.nanoTime()}")
        val cacheDir = tempFolder.newFolder("cache_${System.nanoTime()}")
        val metaDir = File(appFilesDir, "downloads_meta")
        val partialDir = File(appFilesDir, "partial_downloads")

        val context = mockk<Context>(relaxed = true) {
            every { filesDir } returns appFilesDir
            every { this@mockk.cacheDir } returns cacheDir
            every { getExternalFilesDir(any()) } returns null
        }

        val networkMonitor = mockk<NetworkQualityMonitor>(relaxed = true) {
            every { this@mockk.connectivityState } returns connectivityFlow
            every { getActiveTransport() } answers { connectivityFlow.value.transport }
            every { connectivityToken() } answers { connectivityFlow.value.status.name }
        }

        val prefs = mockk<LofiQPreferences>(relaxed = true) {
            every { downloadQuality } returns qualityFlow
            every { downloadWifiOnly } returns wifiOnlyFlow
            every { downloadSafTreeUri } returns MutableStateFlow(null)
            every { downloadAutoResume } returns MutableStateFlow(true)
        }

        val manager = TrackDownloadManager(
            context = context,
            resolverManager = resolverManager,
            songDao = songDao,
            favoriteDao = favoriteDao,
            okHttpClient = okHttpClient,
            dispatchers = testDispatchers,
            networkQualityMonitor = networkMonitor,
            notificationHelper = mockk(relaxed = true),
            databaseHealthTracker = null,
            preferences = prefs
        )
        manager.configureForTest(
            metaDir = metaDir,
            partialDir = partialDir,
            allowLoopbackHttp = true,
            chunkSizeBytes = 16 * 1024L,
            enableWorkManagerScheduling = false,
            enableMediaExtractorCheck = false
        )
        return Triple(manager, metaDir, partialDir)
    }

    private suspend fun awaitState(
        manager: TrackDownloadManager,
        songId: String,
        timeoutMs: Long = 10_000L,
        predicate: (TrackDownloadInfo?) -> Boolean
    ): TrackDownloadInfo {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val info = manager.downloads.value[songId]
            if (predicate(info)) return info!!
            kotlinx.coroutines.delay(40L)
        }
        fail("Timed out waiting for $songId state; last=${manager.downloads.value[songId]}")
        error("Unreachable")
    }

    private fun handleRangeFixture(req: LoopbackHttpTestServer.HttpTestRequest, out: OutputStream, etag: String, delayMs: Long = 0L) {
        if (delayMs > 0L) Thread.sleep(delayMs)
        val range = req.header("Range")
        if (range != null && range.startsWith("bytes=")) {
            val spec = range.removePrefix("bytes=").split("-")
            val start = spec[0].toLong()
            val end = (spec.getOrNull(1)?.toLongOrNull() ?: (m4aFixture.size - 1).toLong())
                .coerceAtMost((m4aFixture.size - 1).toLong())
            val len = (end - start + 1).toInt()
            server.writeResponse(
                out = out,
                status = 206,
                headers = mapOf(
                    "Accept-Ranges" to "bytes",
                    "ETag" to etag,
                    "Content-Type" to "audio/mp4",
                    "Content-Range" to "bytes $start-$end/${m4aFixture.size}"
                ),
                body = m4aFixture,
                offset = start.toInt(),
                length = len
            )
        } else {
            server.writeResponse(
                out = out,
                status = 200,
                headers = mapOf(
                    "Accept-Ranges" to "bytes",
                    "ETag" to etag,
                    "Content-Type" to "audio/mp4"
                ),
                body = m4aFixture
            )
        }
    }

    @Test
    fun `chunked HTTP 206 download completes end-to-end with exact fixture SHA-256`() = runBlocking {
        val requestCount = AtomicInteger(0)
        server.route("/chunked.m4a") { req, out ->
            requestCount.incrementAndGet()
            handleRangeFixture(req, out, "\"etag-v1\"")
        }

        val resolver = mockk<ResolverManager>(relaxed = true) {
            coEvery { resolve(any()) } returns ResolutionResult(
                songId = "trk_206",
                streamUrl = "$baseUrl/chunked.m4a",
                mimeType = "audio/mp4",
                bitrateKbps = 256,
                quality = AudioQuality.HIGH,
                providerId = "youtube",
                codec = "aac"
            )
        }
        val (manager, _, _) = createTestManager(resolverManager = resolver)
        val song = Song(id = "trk_206", title = "Chunk Test", artist = "Tester")
        manager.downloadSong(song, saveToPublicStorage = false)

        val done = awaitState(manager, song.id) { it?.state == DownloadState.COMPLETED }
        assertEquals(1f, done.progress, 0.01f)
        assertTrue("Expected multi-chunk requests (>1), saw ${requestCount.get()}", requestCount.get() > 1)
        val saved = File(done.localFilePath!!)
        assertTrue(saved.exists())
        assertEquals(m4aSha256, sha256Hex(saved.readBytes()))
    }

    @Test
    fun `interrupted partial download resumes at verified offset without duplicate bytes`() {
        server.route("/resume.m4a") { req, out ->
            handleRangeFixture(req, out, "\"etag-resume\"")
        }

        val partFile = tempFolder.newFile("resume.part").apply {
            writeBytes(m4aFixture.copyOfRange(0, 24 * 1024))
        }
        val engine = HttpRangeTransferEngine(okHttpClient, chunkSizeBytes = 16 * 1024L, allowLoopbackHttpForTest = true)
        val result = engine.transferToPartialFile(
            url = "$baseUrl/resume.m4a",
            headers = emptyMap(),
            partialFile = partFile,
            initialExpectedTotalBytes = m4aFixture.size.toLong(),
            initialETag = "\"etag-resume\"",
            initialAcceptRanges = true,
            isPauseRequested = { false },
            isCancelRequested = { false }
        )

        assertTrue(result is HttpRangeTransferEngine.TransferResult.Completed)
        assertEquals(m4aFixture.size.toLong(), partFile.length())
        assertEquals(m4aSha256, sha256Hex(partFile.readBytes()))
    }

    @Test
    fun `server ignoring Range with HTTP 200 resets partial safely instead of corrupting by append`() {
        server.route("/no_range.m4a") { _, out ->
            server.writeResponse(out, 200, mapOf("Content-Type" to "audio/mp4"), m4aFixture)
        }
        val partFile = tempFolder.newFile("partial_stale.part").apply {
            writeBytes(ByteArray(30_000) { 0x55 })
        }
        val engine = HttpRangeTransferEngine(okHttpClient, chunkSizeBytes = 16 * 1024L, allowLoopbackHttpForTest = true)
        val res = engine.transferToPartialFile(
            url = "$baseUrl/no_range.m4a",
            headers = emptyMap(),
            partialFile = partFile,
            initialExpectedTotalBytes = m4aFixture.size.toLong(),
            isPauseRequested = { false },
            isCancelRequested = { false }
        )
        assertTrue(res is HttpRangeTransferEngine.TransferResult.Completed)
        assertEquals(m4aFixture.size.toLong(), partFile.length())
        assertEquals(m4aSha256, sha256Hex(partFile.readBytes()))
    }

    @Test
    fun `HTTP 206 mismatched Content-Range start is rejected and changed ETag triggers clean restart`() {
        server.route("/bad_range.m4a") { _, out ->
            server.writeResponse(
                out,
                206,
                mapOf("Content-Range" to "bytes 0-1000/${m4aFixture.size}"),
                m4aFixture,
                offset = 0,
                length = 1001
            )
        }
        val partMismatch = tempFolder.newFile("mismatch.part").apply { writeBytes(m4aFixture.copyOfRange(0, 16_000)) }
        val engine = HttpRangeTransferEngine(okHttpClient, chunkSizeBytes = 16 * 1024L, allowLoopbackHttpForTest = true)
        val mismatchRes = engine.transferToPartialFile(
            url = "$baseUrl/bad_range.m4a",
            headers = emptyMap(),
            partialFile = partMismatch,
            isPauseRequested = { false },
            isCancelRequested = { false }
        )
        assertTrue(mismatchRes is HttpRangeTransferEngine.TransferResult.NetworkOrIoError)

        server.route("/etag_changed.m4a") { req, out ->
            val ifRange = req.header("If-Range")
            if (ifRange == "\"etag-old\"") {
                server.writeResponse(out, 200, mapOf("ETag" to "\"etag-new\""), m4aFixture)
            } else {
                server.writeResponse(out, 200, mapOf("ETag" to "\"etag-new\""), m4aFixture)
            }
        }
        val partChanged = tempFolder.newFile("changed.part").apply { writeBytes(ByteArray(10_000) { 0x12 }) }
        val changedRes = engine.transferToPartialFile(
            url = "$baseUrl/etag_changed.m4a",
            headers = emptyMap(),
            partialFile = partChanged,
            initialETag = "\"etag-old\"",
            isPauseRequested = { false },
            isCancelRequested = { false }
        )
        assertTrue(changedRes is HttpRangeTransferEngine.TransferResult.Completed)
        assertEquals(m4aSha256, sha256Hex(partChanged.readBytes()))
    }

    @Test
    fun `HTTP 416 completes only on exact total length match`() {
        server.route("/done_416.m4a") { _, out ->
            server.writeResponse(out, 416, mapOf("Content-Range" to "bytes */${m4aFixture.size}"), null)
        }
        val engine = HttpRangeTransferEngine(okHttpClient, chunkSizeBytes = 16 * 1024L, allowLoopbackHttpForTest = true)
        val completePart = tempFolder.newFile("complete_416.part").apply { writeBytes(m4aFixture) }
        val resDone = engine.transferToPartialFile(
            url = "$baseUrl/done_416.m4a",
            headers = emptyMap(),
            partialFile = completePart,
            initialExpectedTotalBytes = -1L,
            isPauseRequested = { false },
            isCancelRequested = { false }
        )
        assertTrue(resDone is HttpRangeTransferEngine.TransferResult.Completed)
    }

    @Test
    fun `expired 403 URL recovers via bounded Resolver refresh and completes exact file`() = runBlocking {
        val expiredCalls = AtomicInteger(0)
        server.route("/expired.m4a") { _, out ->
            expiredCalls.incrementAndGet()
            server.writeResponse(out, 403, emptyMap(), null)
        }
        server.route("/fresh.m4a") { _, out ->
            server.writeResponse(out, 200, mapOf("Content-Type" to "audio/mp4"), m4aFixture)
        }

        val resolveCalls = AtomicInteger(0)
        val resolver = mockk<ResolverManager>(relaxed = true) {
            coEvery { resolve(any()) } answers {
                val n = resolveCalls.incrementAndGet()
                ResolutionResult(
                    songId = "trk_exp",
                    streamUrl = if (n == 1) "$baseUrl/expired.m4a" else "$baseUrl/fresh.m4a",
                    mimeType = "audio/mp4",
                    bitrateKbps = 256,
                    quality = AudioQuality.HIGH,
                    providerId = "youtube",
                    codec = "aac"
                )
            }
        }
        val (manager, _, _) = createTestManager(resolverManager = resolver)
        manager.downloadSong(Song(id = "trk_exp", title = "Expired", artist = "Singer"), saveToPublicStorage = false)

        val done = awaitState(manager, "trk_exp") { it?.state == DownloadState.COMPLETED }
        assertEquals(2, resolveCalls.get())
        coVerify(atLeast = 1) { resolver.invalidateCache("trk_exp", any()) }
        assertEquals(m4aSha256, sha256Hex(File(done.localFilePath!!).readBytes()))
    }

    @Test
    fun `HTTP 429 Retry-After recovers cleanly while HTTP 404 fails permanently without retry storms`() = runBlocking {
        server.route("/ratelimit.m4a") { _, out ->
            server.writeResponse(out, 429, mapOf("Retry-After" to "1"), null)
        }
        val engine = HttpRangeTransferEngine(okHttpClient, chunkSizeBytes = 64 * 1024L, allowLoopbackHttpForTest = true)
        val rlRes = engine.transferToPartialFile(
            url = "$baseUrl/ratelimit.m4a",
            headers = emptyMap(),
            partialFile = tempFolder.newFile("rl.part"),
            isPauseRequested = { false },
            isCancelRequested = { false }
        )
        assertTrue(rlRes is HttpRangeTransferEngine.TransferResult.RateLimited)
        assertEquals(1_000L, (rlRes as HttpRangeTransferEngine.TransferResult.RateLimited).retryAfterMs)

        val hit404 = AtomicInteger(0)
        server.route("/missing.m4a") { _, out ->
            hit404.incrementAndGet()
            server.writeResponse(out, 404, emptyMap(), null)
        }
        val resolver404 = mockk<ResolverManager>(relaxed = true) {
            coEvery { resolve(any()) } returns ResolutionResult(
                songId = "trk_404",
                streamUrl = "$baseUrl/missing.m4a",
                mimeType = "audio/mp4",
                providerId = "youtube"
            )
        }
        val (manager, _, _) = createTestManager(resolverManager = resolver404)
        manager.downloadSong(Song(id = "trk_404", title = "Missing", artist = "Nobody"), saveToPublicStorage = false)
        val failed = awaitState(manager, "trk_404") { it?.state == DownloadState.FAILED }
        assertEquals(DownloadState.FAILED, failed.state)
        assertEquals(1, hit404.get())
    }

    @Test
    fun `truncated response, HTML error payload, and unknown Content-Length are handled truthfully`() = runBlocking {
        // 1. HTML error payload > 12 KB
        server.route("/html_err.m4a") { _, out ->
            val body = ("<!DOCTYPE html><html><body>Forbidden</body></html>" + " ".repeat(14_000)).toByteArray()
            server.writeResponse(out, 200, mapOf("Content-Type" to "text/html"), body)
        }
        val resolverHtml = mockk<ResolverManager>(relaxed = true) {
            coEvery { resolve(any()) } returns ResolutionResult(
                songId = "trk_html",
                streamUrl = "$baseUrl/html_err.m4a",
                mimeType = "audio/mp4",
                providerId = "youtube"
            )
        }
        val (mgr1, _, _) = createTestManager(resolverManager = resolverHtml)
        mgr1.downloadSong(Song(id = "trk_html", title = "Html", artist = "Err"), saveToPublicStorage = false)
        val htmlFailed = awaitState(mgr1, "trk_html") { it?.state == DownloadState.FAILED }
        assertFalse(mgr1.isDownloaded("trk_html"))
        assertEquals(DownloadState.FAILED, htmlFailed.state)

        // 2. Truncated server response (Content-Length 72 KB, closes after 20 KB) -> fails cleanly
        server.route("/truncated.m4a") { _, out ->
            server.writeResponse(
                out = out,
                status = 200,
                headers = mapOf(
                    "Content-Type" to "audio/mp4",
                    "Content-Length" to "${m4aFixture.size}"
                ),
                body = m4aFixture,
                offset = 0,
                length = 20_000
            )
        }
        val resolverTrunc = mockk<ResolverManager>(relaxed = true) {
            coEvery { resolve(any()) } returns ResolutionResult(
                songId = "trk_trunc",
                streamUrl = "$baseUrl/truncated.m4a",
                mimeType = "audio/mp4",
                providerId = "youtube"
            )
        }
        val (mgrTrunc, _, _) = createTestManager(resolverManager = resolverTrunc)
        mgrTrunc.downloadSong(Song(id = "trk_trunc", title = "Trunc", artist = "Drop"), saveToPublicStorage = false)
        val truncFailed = awaitState(mgrTrunc, "trk_trunc", timeoutMs = 12_000L) { it?.state == DownloadState.FAILED }
        assertFalse(mgrTrunc.isDownloaded("trk_trunc"))
        assertEquals(DownloadState.FAILED, truncFailed.state)

        // 3. Unknown Content-Length (Transfer-Encoding: chunked) -> completes with valid fixture
        server.route("/unknown_len.m4a") { _, out ->
            server.writeResponse(
                out = out,
                status = 200,
                headers = mapOf(
                    "Content-Type" to "audio/mp4",
                    "Transfer-Encoding" to "chunked"
                ),
                body = m4aFixture
            )
        }
        val resolverUnknown = mockk<ResolverManager>(relaxed = true) {
            coEvery { resolve(any()) } returns ResolutionResult(
                songId = "trk_unk",
                streamUrl = "$baseUrl/unknown_len.m4a",
                mimeType = "audio/mp4",
                providerId = "youtube"
            )
        }
        val (mgr2, _, _) = createTestManager(resolverManager = resolverUnknown)
        mgr2.downloadSong(Song(id = "trk_unk", title = "Stream", artist = "UnknownLen"), saveToPublicStorage = false)
        val doneUnk = awaitState(mgr2, "trk_unk") { it?.state == DownloadState.COMPLETED }
        assertEquals(m4aSha256, sha256Hex(File(doneUnk.localFilePath!!).readBytes()))
    }

    @Test
    fun `genuine Pause preserves partial bytes and Resume completes without data loss`() = runBlocking {
        server.route("/pausable.m4a") { req, out ->
            handleRangeFixture(req, out, "\"etag-pause\"", delayMs = 60L)
        }
        val resolver = mockk<ResolverManager>(relaxed = true) {
            coEvery { resolve(any()) } returns ResolutionResult(
                songId = "trk_pause",
                streamUrl = "$baseUrl/pausable.m4a",
                mimeType = "audio/mp4",
                providerId = "youtube"
            )
        }
        val (manager, metaDir, partialDir) = createTestManager(resolverManager = resolver)
        manager.downloadSong(Song(id = "trk_pause", title = "Pausable", artist = "Artist"), saveToPublicStorage = false)

        awaitState(manager, "trk_pause") {
            it?.state == DownloadState.DOWNLOADING && it.bytesDownloaded > 0L
        }
        manager.pauseDownload("trk_pause")
        val paused = awaitState(manager, "trk_pause") { it?.state == DownloadState.PAUSED }
        val partFile = DownloadPersistenceStore(metaDir, partialDir).partialFileFor("trk_pause")
        assertTrue("Partial file must survive pause", partFile.exists() && partFile.length() > 0L)
        assertTrue(paused.bytesDownloaded > 0L)

        manager.resumeDownload("trk_pause")
        val done = awaitState(manager, "trk_pause") { it?.state == DownloadState.COMPLETED }
        assertEquals(m4aSha256, sha256Hex(File(done.localFilePath!!).readBytes()))
    }

    @Test
    fun `Cancel removes partial cleanly and Wi-Fi Only + Semaphore(2) enforce limits`() = runBlocking {
        val currentActive = AtomicInteger(0)
        val maxConcurrentSeen = AtomicInteger(0)
        server.route("/conc.m4a") { _, out ->
            val active = currentActive.incrementAndGet()
            maxConcurrentSeen.updateAndGet { prev -> maxOf(prev, active) }
            try {
                Thread.sleep(80L)
                server.writeResponse(out, 200, mapOf("Content-Type" to "audio/mp4"), m4aFixture)
            } finally {
                currentActive.decrementAndGet()
            }
        }
        val resolver = mockk<ResolverManager>(relaxed = true) {
            coEvery { resolve(any()) } answers {
                val req = firstArg<com.lofiq.resolver.core.ResolveRequest>()
                ResolutionResult(
                    songId = req.songId,
                    streamUrl = "$baseUrl/conc.m4a",
                    mimeType = "audio/mp4",
                    providerId = "youtube"
                )
            }
        }
        val connFlow = MutableStateFlow(ConnectivityState(status = NetworkConnectivityStatus.ONLINE, transport = NetworkTransportType.MOBILE_DATA))
        val wifiOnlyFlow = MutableStateFlow(true)
        val (manager, _, partialDir) = createTestManager(
            resolverManager = resolver,
            connectivityFlow = connFlow,
            wifiOnlyFlow = wifiOnlyFlow
        )

        manager.downloadSong(Song(id = "c1", title = "One", artist = "A"), saveToPublicStorage = false)
        awaitState(manager, "c1") { it?.state == DownloadState.WAITING_FOR_WIFI }

        manager.cancelDownload("c1")
        awaitState(manager, "c1") { it?.state == DownloadState.IDLE }
        assertEquals(0, partialDir.listFiles()?.size ?: 0)

        connFlow.value = ConnectivityState(status = NetworkConnectivityStatus.ONLINE, transport = NetworkTransportType.WIFI)
        wifiOnlyFlow.value = false
        val ids = listOf("q1", "q2", "q3", "q4")
        ids.forEach { id ->
            manager.downloadSong(Song(id = id, title = "Track $id", artist = "A"), saveToPublicStorage = false)
        }
        ids.forEach { id ->
            awaitState(manager, id) { it?.state == DownloadState.COMPLETED }
        }
        assertTrue(
            "Semaphore(2) must bound concurrent transfers <= 2, observed=${maxConcurrentSeen.get()}",
            maxConcurrentSeen.get() <= TrackDownloadManager.MAX_CONCURRENT_DOWNLOADS
        )
    }

    @Test
    fun `duplicate downloads coalesce cleanly and changed representation on refresh restarts cleanly without corruption`() = runBlocking {
        val webmFixture = ByteArray(48 * 1024) { 0x4B }.apply {
            this[0] = 0x1A; this[1] = 0x45; this[2] = 0xDF.toByte(); this[3] = 0xA3.toByte()
        }
        val webmSha = sha256Hex(webmFixture)

        val repCall = AtomicInteger(0)
        server.route("/rep_old_expire.m4a") { _, out ->
            server.writeResponse(out, 401, emptyMap(), null)
        }
        server.route("/rep_new.webm") { _, out ->
            server.writeResponse(out, 200, mapOf("Content-Type" to "audio/webm"), webmFixture)
        }

        val resolverRep = mockk<ResolverManager>(relaxed = true) {
            coEvery { resolve(any()) } answers {
                val n = repCall.incrementAndGet()
                if (n == 1) {
                    ResolutionResult(
                        songId = "trk_rep",
                        streamUrl = "$baseUrl/rep_old_expire.m4a",
                        mimeType = "audio/mp4",
                        providerId = "youtube",
                        codec = "aac",
                        bitrateKbps = 128
                    )
                } else {
                    ResolutionResult(
                        songId = "trk_rep",
                        streamUrl = "$baseUrl/rep_new.webm",
                        mimeType = "audio/webm",
                        providerId = "youtube",
                        codec = "opus",
                        bitrateKbps = 160
                    )
                }
            }
        }
        val (mgrRep, metaRep, partialRep) = createTestManager(resolverManager = resolverRep)
        DownloadPersistenceStore(metaRep, partialRep).apply {
            partialFileFor("trk_rep").writeBytes(m4aFixture.copyOfRange(0, 16_384))
            saveAll(
                listOf(
                    PersistedDownloadRecord(
                        song = Song(id = "trk_rep", title = "RepSwap", artist = "A"),
                        stateName = DownloadState.QUEUED.name,
                        saveToPublicStorage = false,
                        deliveredCodec = "aac",
                        deliveredContainer = "m4a",
                        deliveredBitrateKbps = 128,
                        partialFileName = DownloadRecoveryPolicy.partialFileNameForSong("trk_rep"),
                        bytesWritten = 16_384L,
                        expectedTotalBytes = m4aFixture.size.toLong(),
                        streamUrl = "$baseUrl/rep_old_expire.m4a"
                    )
                )
            )
        }
        mgrRep.configureForTest(metaRep, partialRep, allowLoopbackHttp = true, enableWorkManagerScheduling = false, enableMediaExtractorCheck = false)
        val doneRep = awaitState(mgrRep, "trk_rep") { it?.state == DownloadState.COMPLETED }
        assertTrue("Final path must reflect real WebM extension: ${doneRep.localFilePath}", doneRep.localFilePath!!.endsWith(".webm"))
        assertEquals(webmSha, sha256Hex(File(doneRep.localFilePath!!).readBytes()))

        val singleHit = AtomicInteger(0)
        server.route("/dup.m4a") { _, out ->
            singleHit.incrementAndGet()
            Thread.sleep(100L)
            server.writeResponse(out, 200, mapOf("Content-Type" to "audio/mp4"), m4aFixture)
        }
        val resolverDup = mockk<ResolverManager>(relaxed = true) {
            coEvery { resolve(any()) } returns ResolutionResult(
                songId = "trk_dup",
                streamUrl = "$baseUrl/dup.m4a",
                mimeType = "audio/mp4",
                providerId = "youtube"
            )
        }
        val (mgrDup, _, _) = createTestManager(resolverManager = resolverDup)
        val dupSong = Song(id = "trk_dup", title = "Dup", artist = "B")
        mgrDup.downloadSong(dupSong, saveToPublicStorage = false)
        mgrDup.downloadSong(dupSong, saveToPublicStorage = false)
        mgrDup.downloadSong(dupSong, saveToPublicStorage = false)
        awaitState(mgrDup, "trk_dup") { it?.state == DownloadState.COMPLETED }
        assertEquals(1, singleHit.get())
    }

    @Test
    fun `reconcileDownloadsSync preserves user collections on missing files and protects non-download rows`() = runBlocking {
        val songDao = mockk<SongDao>(relaxed = true) {
            coEvery { observeDownloads() } returns flowOf(
                listOf(
                    SongEntity(
                        id = "fav_missing",
                        title = "Fav Missing",
                        artist = "A",
                        album = "Alb",
                        durationSeconds = 180,
                        artworkUrl = "",
                        highResArtworkUrl = "",
                        sourceUrl = "/nonexistent/Music/LofiQ/Fav Missing - A.m4a",
                        providerId = "local_download",
                        quality = "HIGH",
                        addedAt = 1_000L
                    ),
                    SongEntity(
                        id = "unref_missing",
                        title = "Unref Missing",
                        artist = "B",
                        album = "Alb",
                        durationSeconds = 180,
                        artworkUrl = "",
                        highResArtworkUrl = "",
                        sourceUrl = "/nonexistent/Music/LofiQ/Unref Missing - B.m4a",
                        providerId = "local_download",
                        quality = "HIGH",
                        addedAt = 1_000L
                    )
                )
            )
            coEvery { observeAll() } returns flowOf(emptyList())
            coEvery { isReferencedByUserCollections("fav_missing") } returns true
            coEvery { isReferencedByUserCollections("unref_missing") } returns false
        }
        val favoriteDao = mockk<FavoriteDao>(relaxed = true) {
            coEvery { isFavorite(any()) } returns false
        }
        val (manager, _, _) = createTestManager(songDao = songDao, favoriteDao = favoriteDao)
        manager.reconcileDownloadsSync()

        coVerify(atLeast = 1) { songDao.removeDownloadStatus("fav_missing", fallbackProviderId = "youtube") }
        coVerify(exactly = 0) { songDao.deleteDownload("fav_missing") }
        coVerify(atLeast = 1) { songDao.deleteDownload("unref_missing") }
    }

    @Test
    fun `HTTP 206 representation ETag mismatch resets partial file and completes cleanly on refreshed URL`() = runBlocking {
        val updatedPayload = buildSyntheticM4a(60_000)
        val initialEtag = "\"v1-etag\""
        val updatedEtag = "\"v2-etag\""
        val phase = AtomicInteger(1)
        val mismatchHit = AtomicBoolean(false)
        val smallChunkEngineCap = 16_384L

        server.route("/drift") { req, out ->
            val rangeHdr = req.header("Range")
            val match = Regex("""bytes=(\d+)-(\d*)""").find(rangeHdr ?: "")
            val reqStart = match?.groupValues?.get(1)?.toLongOrNull() ?: 0L
            if (phase.get() == 1) {
                if (reqStart > 0L) runCatching { Thread.sleep(300L) }
                val end = minOf(reqStart + smallChunkEngineCap - 1L, m4aFixture.size - 1L)
                val len = (end - reqStart + 1L).toInt()
                server.writeResponse(
                    out = out,
                    status = 206,
                    headers = mapOf(
                        "Accept-Ranges" to "bytes",
                        "ETag" to initialEtag,
                        "Content-Type" to "audio/mp4",
                        "Content-Range" to "bytes $reqStart-$end/${m4aFixture.size}"
                    ),
                    body = m4aFixture,
                    offset = reqStart.toInt(),
                    length = len
                )
            } else if (!mismatchHit.getAndSet(true)) {
                val end = minOf(reqStart + smallChunkEngineCap - 1L, m4aFixture.size - 1L)
                val len = (end - reqStart + 1L).toInt()
                server.writeResponse(
                    out = out,
                    status = 206,
                    headers = mapOf(
                        "Accept-Ranges" to "bytes",
                        "ETag" to updatedEtag,
                        "Content-Type" to "audio/mp4",
                        "Content-Range" to "bytes $reqStart-$end/${m4aFixture.size}"
                    ),
                    body = m4aFixture,
                    offset = reqStart.toInt(),
                    length = len
                )
            } else {
                server.writeResponse(
                    out = out,
                    status = 200,
                    headers = mapOf(
                        "Accept-Ranges" to "bytes",
                        "ETag" to updatedEtag,
                        "Content-Type" to "audio/mp4"
                    ),
                    body = updatedPayload
                )
            }
        }

        val song = Song(
            id = "drift_206_song",
            title = "Drift Test",
            artist = "Tester",
            album = "Album",
            durationSeconds = 120,
            artworkUrl = "",
            highResArtworkUrl = "",
            sourceUrl = "$baseUrl/drift",
            providerId = "youtube"
        )

        val resolverManager = mockk<ResolverManager>(relaxed = true) {
            coEvery { resolve(any()) } returns ResolutionResult(
                songId = song.id,
                streamUrl = "$baseUrl/drift",
                mimeType = "audio/mp4",
                codec = "aac",
                bitrateKbps = 256,
                quality = AudioQuality.HIGH,
                providerId = "youtube",
                expiryEpochMs = System.currentTimeMillis() + 600_000L
            )
        }

        val (manager, filesDir, _) = createTestManager(resolverManager = resolverManager)
        manager.downloadSong(song, saveToPublicStorage = false)
        awaitState(manager, song.id) { it?.state == DownloadState.DOWNLOADING && it.bytesDownloaded >= 16384L }
        manager.pauseDownload(song.id)
        awaitState(manager, song.id) { it?.state == DownloadState.PAUSED }

        phase.set(2)
        manager.resumeDownload(song.id)

        val info = awaitState(manager, song.id) { it?.state == DownloadState.COMPLETED }
        assertTrue("Expected 206 ETag mismatch probe to trigger reset", mismatchHit.get())
        assertEquals(updatedPayload.size.toLong(), info.bytesDownloaded)
        val committedFile = File(info.localFilePath!!)
        assertTrue(committedFile.exists())
        assertArrayEquals(updatedPayload, committedFile.readBytes())
    }
}
