package com.lofiq.security

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.util.Log
import com.lofiq.core.common.DispatcherProvider
import com.lofiq.core.security.AuthWebViewPolicy
import com.lofiq.core.security.SafeFilePathValidator
import com.lofiq.core.update.AppUpdateManager
import com.lofiq.core.update.EndpointType
import com.lofiq.core.update.MetadataValidationException
import com.lofiq.feature.sync.ListenTogetherManager
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest

@OptIn(ExperimentalCoroutinesApi::class)
class UpdateSecurityAndStorageRoomTest {

    private val testDispatcher = UnconfinedTestDispatcher()
    private val testDispatchers = object : DispatcherProvider {
        override val main: CoroutineDispatcher = testDispatcher
        override val io: CoroutineDispatcher = testDispatcher
        override val default: CoroutineDispatcher = testDispatcher
        override val unconfined: CoroutineDispatcher = testDispatcher
    }

    private lateinit var tempDir: File
    private lateinit var mockContext: Context
    private lateinit var mockPm: PackageManager

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.i(any(), any()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.e(any(), any<String>()) } returns 0
        tempDir = Files.createTempDirectory("lofiq_ota_sec").toFile()
        mockContext = mockk(relaxed = true)
        mockPm = mockk(relaxed = true)
        every { mockContext.cacheDir } returns tempDir
        every { mockContext.packageName } returns "com.sargamify.app"
        every { mockContext.packageManager } returns mockPm
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
        unmockkAll()
    }

    @Test
    fun `verifyApkPackage fails closed when PackageManager is null or APK has no certificates`() {
        val manager = AppUpdateManager(OkHttpClient())
        val apkFile = File(tempDir, "test.apk").apply { writeText("apk") }

        every { mockContext.packageManager } returns null
        assertFalse(
            "Null PackageManager MUST fail closed",
            manager.verifyApkPackage(mockContext, apkFile, "com.sargamify.app", 100, minVersionCode = 74L)
        )

        every { mockContext.packageManager } returns mockPm
        val unsignedInfo = PackageInfo().apply {
            packageName = "com.sargamify.app"
            @Suppress("DEPRECATION")
            versionCode = 100
        }
        every { mockPm.getPackageArchiveInfo(apkFile.absolutePath, any<Int>()) } returns unsignedInfo
        assertFalse(
            "Unsigned APK with no certificates MUST fail closed",
            manager.verifyApkPackage(mockContext, apkFile, "com.sargamify.app", 100, minVersionCode = 74L)
        )
    }

    @Test
    fun `verifyApkPackage rejects untrusted signing certificate mismatch against installed app and pinned key`() {
        val manager = AppUpdateManager(OkHttpClient())
        val apkFile = File(tempDir, "evil.apk").apply { writeText("apk") }

        val trustedBytes = "GENUINE_CERT".toByteArray()
        val attackerBytes = "ATTACKER_CERT".toByteArray()
        val trustedHash = MessageDigest.getInstance("SHA-256").digest(trustedBytes).joinToString("") { "%02x".format(it) }
        manager.trustedSignerSha256s = setOf(trustedHash)

        val trustedSig = mockk<Signature> { every { toByteArray() } returns trustedBytes }
        val attackerSig = mockk<Signature> { every { toByteArray() } returns attackerBytes }

        val attackerApkInfo = PackageInfo().apply {
            packageName = "com.sargamify.app"
            @Suppress("DEPRECATION")
            versionCode = 100
            @Suppress("DEPRECATION")
            signatures = arrayOf(attackerSig)
        }
        val installedInfo = PackageInfo().apply {
            packageName = "com.sargamify.app"
            @Suppress("DEPRECATION")
            versionCode = 74
            @Suppress("DEPRECATION")
            signatures = arrayOf(trustedSig)
        }
        every { mockPm.getPackageArchiveInfo(apkFile.absolutePath, any<Int>()) } returns attackerApkInfo
        every { mockPm.getPackageInfo("com.sargamify.app", any<Int>()) } returns installedInfo

        assertFalse(
            "Attacker-signed APK MUST be rejected even with matching package name and higher versionCode",
            manager.verifyApkPackage(mockContext, apkFile, "com.sargamify.app", 100, minVersionCode = 74L)
        )
    }

    @Test(expected = MetadataValidationException::class)
    fun `parseAndValidateMetadata rejects untrusted apkUrl domain`() {
        val manager = AppUpdateManager(OkHttpClient())
        val maliciousJson = """
            {
              "versionCode": 99,
              "versionName": "2.0.0",
              "apkUrl": "https://evil-cdn.attacker.example/LofiQ.apk",
              "checksum": "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
            }
        """.trimIndent()
        manager.parseAndValidateMetadata(maliciousJson, AppUpdateManager.PRIMARY_ENDPOINT)
    }

    @Test
    fun `downloadApk fails closed when expected checksum is missing or URL untrusted`() = runTest {
        val manager = AppUpdateManager(OkHttpClient())
        val missingSha = manager.downloadApk(
            context = mockContext,
            apkUrl = "https://lofiq-web.vercel.app/downloads/LofiQ.apk",
            expectedChecksum = null,
            endpointType = EndpointType.PRIMARY
        ) {}
        assertTrue(missingSha.isFailure)

        val badHost = manager.downloadApk(
            context = mockContext,
            apkUrl = "http://lofiq-web.vercel.app/downloads/LofiQ.apk",
            expectedChecksum = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            endpointType = EndpointType.PRIMARY
        ) {}
        assertTrue(badHost.isFailure)
    }

    @Test
    fun `SafeFilePathValidator blocks path traversal and external user music deletions`() {
        val managedRoot = File(tempDir, "Music/LofiQ").apply { mkdirs() }
        val userOutsideDir = File(tempDir, "Music/Personal").apply { mkdirs() }
        val legitimate = File(managedRoot, "song.m4a").apply { writeText("audio") }
        val outsideFile = File(userOutsideDir, "private.mp3").apply { writeText("keep") }

        assertNotNull(SafeFilePathValidator.resolveManagedFileForDeletion(legitimate.absolutePath, listOf(managedRoot)))
        assertNull(SafeFilePathValidator.resolveManagedFileForDeletion(outsideFile.absolutePath, listOf(managedRoot)))

        val traversalPath = File(managedRoot, "../../Music/Personal/private.mp3").path
        assertNull("Path traversal escaping managed root must be blocked", SafeFilePathValidator.resolveManagedFileForDeletion(traversalPath, listOf(managedRoot)))
        assertNull(SafeFilePathValidator.resolveManagedFileForDeletion("content://media/external/audio/media/1", listOf(managedRoot)))
        assertTrue("External user file must remain intact", outsideFile.exists())

        // Remote cloud sourceUrl sanitization rejects local file paths
        assertEquals("", AuthWebViewPolicy.sanitizeRemoteSourceUrl("file:///sdcard/Music/secret.mp3"))
        assertEquals("", AuthWebViewPolicy.sanitizeRemoteSourceUrl("/data/user/0/com.sargamify.app/files/secret"))
        assertEquals("https://example.com/stream", AuthWebViewPolicy.sanitizeRemoteSourceUrl("https://example.com/stream"))
    }

    @Test
    fun `ListenTogetherManager enforces high-entropy room codes, expiry, traversal guard and rate limiting`() {
        val manager = ListenTogetherManager(testDispatchers)
        val generated = (1..25).map { manager.generateSecureRoomCode() }.toSet()
        assertEquals("Expected 25 distinct high-entropy room codes", 25, generated.size)
        assertTrue(generated.all { it.matches(Regex("^SRG-[A-Z0-9]{8}$")) })

        // Reject traversal / malformed room codes
        assertEquals("", manager.normalizeCode("../users/victim"))
        assertEquals("", manager.normalizeCode("rooms/SRG-1001/extra"))
        assertEquals("SRG-1001", manager.normalizeCode("1001"))

        // Expiry check
        assertTrue(manager.isRoomExpired(expiresAtMs = 1_000L, nowMs = 2_000L))
        assertFalse(manager.isRoomExpired(expiresAtMs = 5_000L, nowMs = 2_000L))

        // Join attempt rate limiting
        manager.resetJoinRateLimit()
        repeat(4) {
            manager.recordFailedJoinAttempt(nowMs = 10_000L)
            assertFalse(manager.isJoinRateLimited(nowMs = 10_000L))
        }
        manager.recordFailedJoinAttempt(nowMs = 10_000L)
        assertTrue("5th failed attempt in window triggers rate limit", manager.isJoinRateLimited(nowMs = 15_000L))
        assertFalse("Rate limit expires after window", manager.isJoinRateLimited(nowMs = 50_000L))
    }
}
