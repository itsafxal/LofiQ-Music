package com.lofiq.data.download

import android.content.Context
import android.content.Intent
import com.lofiq.core.common.OfflinePlayabilityChecker
import com.lofiq.core.model.AudioQuality
import com.lofiq.core.model.Song
import com.lofiq.core.security.SafeFilePathValidator
import com.lofiq.data.repository.SettingsRepository
import com.lofiq.resolver.cache.ResolutionCache
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

class Fix25DownloadArchitectureAndIntegrityTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun buildSyntheticM4a(totalSize: Int = 24_000): ByteArray {
        val bytes = ByteArray(totalSize) { i -> ((i * 31 + 7) and 0xFF).toByte() }
        // ISO BMFF header: size (20) + "ftyp" + "M4A "
        bytes[0] = 0x00; bytes[1] = 0x00; bytes[2] = 0x00; bytes[3] = 0x14
        "ftyp".toByteArray(StandardCharsets.US_ASCII).copyInto(bytes, destinationOffset = 4)
        "M4A ".toByteArray(StandardCharsets.US_ASCII).copyInto(bytes, destinationOffset = 8)
        return bytes
    }

    private fun buildSyntheticWebm(totalSize: Int = 24_000): ByteArray {
        val bytes = ByteArray(totalSize) { 0x2A }
        bytes[0] = 0x1A; bytes[1] = 0x45; bytes[2] = 0xDF.toByte(); bytes[3] = 0xA3.toByte()
        return bytes
    }

    private fun buildSyntheticId3Mp3WithReplayGain(totalSize: Int = 24_000): ByteArray {
        // Build ID3v2.3 tag containing a TXXX frame for REPLAYGAIN_TRACK_GAIN
        val descBytes = "REPLAYGAIN_TRACK_GAIN\u0000".toByteArray(StandardCharsets.ISO_8859_1)
        val valBytes = "-6.42 dB".toByteArray(StandardCharsets.ISO_8859_1)
        val txxxPayload = ByteArray(1 + descBytes.size + valBytes.size)
        txxxPayload[0] = 0x00 // ISO-8859-1
        descBytes.copyInto(txxxPayload, destinationOffset = 1)
        valBytes.copyInto(txxxPayload, destinationOffset = 1 + descBytes.size)

        val txxxFrame = ByteBuffer.allocate(10 + txxxPayload.size)
            .put("TXXX".toByteArray(StandardCharsets.US_ASCII))
            .putInt(txxxPayload.size)
            .putShort(0)
            .put(txxxPayload)
            .array()

        val tagSize = txxxFrame.size
        val header = byteArrayOf(
            'I'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte(),
            3, 0, 0,
            ((tagSize shr 21) and 0x7F).toByte(),
            ((tagSize shr 14) and 0x7F).toByte(),
            ((tagSize shr 7) and 0x7F).toByte(),
            (tagSize and 0x7F).toByte()
        )
        val audioPayload = ByteArray(totalSize) { i -> if (i % 2 == 0) 0xFF.toByte() else 0xFB.toByte() }
        return header + txxxFrame + audioPayload
    }

    @Test
    fun `container validator verifies real containers and rejects HTML errors, tiny files, and truncated transfers`() {
        val m4a = tempFolder.newFile("valid.m4a").apply { writeBytes(buildSyntheticM4a(24_000)) }
        val reportM4a = AudioContainerIntegrityValidator.verifyFile(m4a, expectedBytes = 24_000L, trackPresenceVerifier = { true })
        assertTrue(reportM4a.isValid)
        assertEquals(AudioContainerIntegrityValidator.AudioContainer.M4A, reportM4a.container)

        val webm = tempFolder.newFile("valid.webm").apply { writeBytes(buildSyntheticWebm(24_000)) }
        val reportWebm = AudioContainerIntegrityValidator.verifyFile(webm, expectedBytes = 24_000L, trackPresenceVerifier = { true })
        assertTrue(reportWebm.isValid)
        assertEquals(AudioContainerIntegrityValidator.AudioContainer.WEBM, reportWebm.container)

        // > 10 KB HTML error page masquerading as audio must fail!
        val htmlFile = tempFolder.newFile("error.m4a").apply {
            val html = "<!DOCTYPE html><html><body>Access Denied</body></html>" + " ".repeat(15_000)
            writeText(html)
        }
        val reportHtml = AudioContainerIntegrityValidator.verifyFile(htmlFile, expectedBytes = htmlFile.length(), trackPresenceVerifier = { true })
        assertFalse(reportHtml.isValid)
        assertEquals(AudioContainerIntegrityValidator.IntegrityFailureReason.HTML_OR_TEXT_ERROR_PAYLOAD, reportHtml.failureReason)

        // Truncated valid M4A header must fail when expected length differs!
        val truncatedReport = AudioContainerIntegrityValidator.verifyFile(m4a, expectedBytes = 48_000L, trackPresenceVerifier = { true })
        assertFalse(truncatedReport.isValid)
        assertEquals(AudioContainerIntegrityValidator.IntegrityFailureReason.SIZE_MISMATCH_TRUNCATED, truncatedReport.failureReason)

        // Tiny file < 10 KB must fail
        val tiny = tempFolder.newFile("tiny.m4a").apply { writeBytes(buildSyntheticM4a(2_000)) }
        val reportTiny = AudioContainerIntegrityValidator.verifyFile(tiny, expectedBytes = 2_000L, trackPresenceVerifier = { true })
        assertFalse(reportTiny.isValid)
        assertEquals(AudioContainerIntegrityValidator.IntegrityFailureReason.TOO_SMALL, reportTiny.failureReason)

        // Random invalid binary garbage must fail
        val garbage = tempFolder.newFile("bad.m4a").apply { writeBytes(ByteArray(20_000) { 0x11 }) }
        val reportGarbage = AudioContainerIntegrityValidator.verifyFile(garbage, expectedBytes = 20_000L, trackPresenceVerifier = { true })
        assertFalse(reportGarbage.isValid)
        assertEquals(AudioContainerIntegrityValidator.IntegrityFailureReason.INVALID_OR_UNRECOGNIZED_CONTAINER, reportGarbage.failureReason)
    }

    @Test
    fun `offline MIME resolution and playability checker support M4A, MP3, WebM, Ogg, FLAC, Opus and content URIs`() {
        assertEquals("audio/mp4", AudioContainerIntegrityValidator.mimeTypeForPathOrUri("/storage/emulated/0/Music/LofiQ/Song.m4a"))
        assertEquals("audio/mpeg", AudioContainerIntegrityValidator.mimeTypeForPathOrUri("/storage/emulated/0/Music/LofiQ/Song.mp3"))
        assertEquals("audio/webm", AudioContainerIntegrityValidator.mimeTypeForPathOrUri("/storage/emulated/0/Music/LofiQ/Song.webm"))
        assertEquals("audio/ogg", AudioContainerIntegrityValidator.mimeTypeForPathOrUri("/storage/emulated/0/Music/LofiQ/Song.opus"))
        assertEquals("audio/flac", AudioContainerIntegrityValidator.mimeTypeForPathOrUri("/storage/emulated/0/Music/LofiQ/Song.flac"))
        assertNull(AudioContainerIntegrityValidator.mimeTypeForPathOrUri("content://media/external/audio/media/42"))

        assertTrue(OfflinePlayabilityChecker.hasSupportedAudioExtension("Track - Artist.webm"))
        assertTrue(OfflinePlayabilityChecker.hasSupportedAudioExtension("Track - Artist.flac"))
        assertFalse(OfflinePlayabilityChecker.hasSupportedAudioExtension("Track - Artist.html"))
    }

    @Test
    fun `DownloadRecoveryPolicy validates Content-Range, Retry-After, and stream representation compatibility`() {
        val validRange = DownloadRecoveryPolicy.parseContentRangeHeader("bytes 524288-1048575/2097152")
        assertNotNull(validRange)
        assertEquals(524_288L, validRange!!.start)
        assertEquals(1_048_575L, validRange.end)
        assertEquals(2_097_152L, validRange.totalLength)

        val unsatisfied = DownloadRecoveryPolicy.parseContentRangeHeader("bytes */2097152")
        assertNotNull(unsatisfied)
        assertEquals(-1L, unsatisfied!!.start)
        assertEquals(2_097_152L, unsatisfied.totalLength)

        assertEquals(7_000L, DownloadRecoveryPolicy.parseRetryAfterMs("7"))

        // Same container/codec/bitrate is compatible
        assertTrue(
            DownloadRecoveryPolicy.isRepresentationCompatible(
                previousCodec = "aac",
                newCodec = "aac",
                previousContainer = "m4a",
                newContainer = "m4a",
                previousBitrateKbps = 128,
                newBitrateKbps = 128,
                previousExpectedBytes = 500_000L,
                newExpectedBytes = 500_000L
            )
        )
        // Switching container or bitrate on resumed partial must reject unsafe append
        assertFalse(
            DownloadRecoveryPolicy.isRepresentationCompatible(
                previousCodec = "aac",
                newCodec = "opus",
                previousContainer = "m4a",
                newContainer = "webm",
                previousBitrateKbps = 128,
                newBitrateKbps = 160,
                previousExpectedBytes = 500_000L,
                newExpectedBytes = 500_000L
            )
        )
    }

    @Test
    fun `DownloadPersistenceStore recovers interrupted tasks safely, reconciles partial bytes, and strips sensitive auth headers`() {
        val metaDir = tempFolder.newFolder("meta")
        val partialDir = tempFolder.newFolder("partial")
        val store = DownloadPersistenceStore(metaDir, partialDir)

        val songDownloading = Song(id = "s_dl", title = "Interrupted Track", artist = "Artist A")
        val songPaused = Song(id = "s_pause", title = "Paused Track", artist = "Artist B")
        val partDl = store.partialFileFor(songDownloading.id).apply { writeBytes(ByteArray(32_768)) }
        store.partialFileFor(songPaused.id).apply { writeBytes(ByteArray(16_384)) }

        store.saveAll(
            listOf(
                PersistedDownloadRecord(
                    song = songDownloading,
                    stateName = DownloadState.DOWNLOADING.name,
                    partialFileName = partDl.name,
                    bytesWritten = 99_999L, // intentionally stale vs disk length
                    expectedTotalBytes = 128_000L,
                    streamUrl = "https://cdn.example.com/signed?token=secret",
                    streamHeaders = mapOf("Authorization" to "Bearer super_secret_token")
                ),
                PersistedDownloadRecord(
                    song = songPaused,
                    stateName = DownloadState.PAUSED.name,
                    partialFileName = DownloadRecoveryPolicy.partialFileNameForSong(songPaused.id),
                    bytesWritten = 16_384L,
                    userPaused = true
                )
            )
        )

        val rawJson = File(metaDir, "queue_state_v1.json").readText()
        assertFalse("Auth headers must never persist to disk", rawJson.contains("super_secret_token"))
        assertFalse("Signed stream URLs must never persist to disk", rawJson.contains("token=secret"))

        // Cold boot reload in a fresh instance
        val reloaded = DownloadPersistenceStore(metaDir, partialDir).loadAndRecover()
        val recDl = reloaded["s_dl"]!!
        assertEquals(DownloadState.QUEUED.name, recDl.stateName) // never stuck in DOWNLOADING!
        assertEquals(32_768L, recDl.bytesWritten) // reconciled to real filesystem partial length
        assertTrue(recDl.streamHeaders.isEmpty())
        assertNull(recDl.streamUrl)

        val recPaused = reloaded["s_pause"]!!
        assertEquals(DownloadState.PAUSED.name, recPaused.stateName)
        assertTrue(recPaused.userPaused)
    }

    @Test
    fun `AudioTagEmbedder preserves ReplayGain TXXX frames in MP3 and leaves WebM Opus untouched`() {
        val mp3File = tempFolder.newFile("tagged.mp3").apply {
            writeBytes(buildSyntheticId3Mp3WithReplayGain(16_000))
        }
        val ok = AudioTagEmbedder.embedMetadata(
            audioFile = mp3File,
            title = "മലയാളം ഗാനം",
            artist = "தமிழ் கலைஞர்",
            album = "हिन्दी एल्बम",
            rawArtworkBytes = null
        )
        assertTrue(ok)
        val afterBytes = mp3File.readBytes()
        val afterStr = String(afterBytes, StandardCharsets.ISO_8859_1)
        assertTrue("Existing TXXX frame must be preserved", afterStr.contains("TXXX"))
        assertTrue("Existing REPLAYGAIN_TRACK_GAIN must be preserved", afterStr.contains("REPLAYGAIN_TRACK_GAIN"))
        assertTrue("Existing ReplayGain gain value must be preserved", afterStr.contains("-6.42 dB"))

        // WebM/Opus must NOT be mutated (preserving container & R128/Opus gain headers intact)
        val webmBytes = buildSyntheticWebm(20_000)
        val webmDigestBefore = MessageDigest.getInstance("SHA-256").digest(webmBytes)
        val webmFile = tempFolder.newFile("untouched.webm").apply { writeBytes(webmBytes) }
        val taggedWebm = AudioTagEmbedder.embedMetadata(webmFile, "Title", "Artist", "Album", null)
        assertFalse(taggedWebm)
        val webmDigestAfter = MessageDigest.getInstance("SHA-256").digest(webmFile.readBytes())
        assertArrayEquals(webmDigestBefore, webmDigestAfter)
    }

    @Test
    fun `SafeFilePathValidator and Clear Cache protect downloads, partials, and user Local Music files`() = runBlocking {
        val filesRoot = tempFolder.newFolder("files")
        val partialDir = File(filesRoot, "partial_downloads").apply { mkdirs() }
        val downloadsDir = File(filesRoot, "downloads").apply { mkdirs() }
        val localMusicDir = tempFolder.newFolder("LocalMusic")

        val partialFile = File(partialDir, "partial_s1.m4a.part").apply { writeBytes(ByteArray(16_000)) }
        val offlineFile = File(downloadsDir, "Song.m4a").apply { writeBytes(buildSyntheticM4a(24_000)) }
        val localMusicFile = File(localMusicDir, "UserOwned.flac").apply { writeBytes(ByteArray(24_000)) }

        // Clear cache clears ResolutionCache only — never partial or completed downloads
        val mockCache = mockk<ResolutionCache>(relaxed = true)
        val mockPrefs = mockk<com.lofiq.core.datastore.LofiQPreferences>(relaxed = true)
        val settingsRepo = SettingsRepository(mockPrefs, mockCache)
        settingsRepo.clearCache()
        coVerify(exactly = 1) { mockCache.clear() }
        assertTrue(partialFile.exists())
        assertTrue(offlineFile.exists())

        // SafeFilePathValidator blocks deleting unrelated Local Music files outside managed download roots
        val blocked = SafeFilePathValidator.resolveManagedFileForDeletion(
            targetPath = localMusicFile.absolutePath,
            managedRoots = listOf(downloadsDir, partialDir)
        )
        assertNull(blocked)
        assertTrue(localMusicFile.exists())

        val allowed = SafeFilePathValidator.resolveManagedFileForDeletion(
            targetPath = offlineFile.absolutePath,
            managedRoots = listOf(downloadsDir, partialDir)
        )
        assertNotNull(allowed)
    }

    @Test
    fun `TrackDownloadManager removes MediaStore DATA queries and preserves collection safeguards`() {
        val candidateA = File("src/main/java/com/lofiq/data/download/TrackDownloadManager.kt")
        val candidateB = File("app/src/main/java/com/lofiq/data/download/TrackDownloadManager.kt")
        val managerFile = if (candidateA.exists()) candidateA else candidateB
        val managerClassSource = managerFile.readText()
        // Verify deprecated MediaStore.DATA is gone and Room user collection safeguard remains
        assertFalse(
            "Deprecated MediaStore.Audio.Media.DATA must not be restored",
            managerClassSource.contains("MediaStore.Audio.Media.DATA")
        )
        assertTrue(
            "User collection safeguard must remain intact",
            managerClassSource.contains("isReferencedByUserCollections")
        )

        val ctx = mockk<Context>(relaxed = true)
        val safDescriptor = SafDownloadStorage.inspectSafFolder(ctx, null)
        assertEquals(SafDownloadStorage.SafFolderStatus.NOT_CONFIGURED, safDescriptor.status)
        assertEquals("Music/LofiQ (Default)", safDescriptor.displayLabel)

        // Insufficient disk space check rejects safely when space falls below required + 10 MB headroom
        try {
            SafDownloadStorage.freeSpaceOverrideBytes = 5L * 1024L * 1024L
            assertFalse(SafDownloadStorage.hasSufficientFreeSpace(tempFolder.root, 20L * 1024L * 1024L))
        } finally {
            SafDownloadStorage.freeSpaceOverrideBytes = null
        }
    }
}
