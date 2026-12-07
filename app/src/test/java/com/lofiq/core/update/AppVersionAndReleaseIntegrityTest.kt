package com.lofiq.core.update

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import com.lofiq.core.common.AppVersionProvider
import io.mockk.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.File

class AppVersionAndReleaseIntegrityTest {

    private lateinit var mockContext: Context
    private lateinit var mockPackageManager: PackageManager
    private lateinit var appUpdateManager: AppUpdateManager

    @Before
    fun setUp() {
        mockContext = mockk(relaxed = true)
        mockPackageManager = mockk(relaxed = true)
        every { mockContext.packageName } returns "com.sargamify.app"
        every { mockContext.packageManager } returns mockPackageManager

        appUpdateManager = AppUpdateManager(
            okHttpClient = mockk(relaxed = true)
        )
    }

    @After
    fun tearDown() {
        clearAllMocks()
    }

    @Test
    fun `test AppVersionProvider reads installed package info accurately`() {
        val packageInfo = PackageInfo().apply {
            versionName = "1.1.9"
            @Suppress("DEPRECATION")
            versionCode = 73
        }
        every { mockPackageManager.getPackageInfo("com.sargamify.app", any<Int>()) } returns packageInfo

        val version = AppVersionProvider.resolveVersion(mockContext)
        assertEquals("1.1.9", version.versionName)
        assertEquals(73L, version.versionCode)
        assertEquals("v1.1.9", version.displayVersion)
        assertEquals("Build 73", version.displayBuild)
    }

    @Test
    fun `test newer version detection returns update available`() {
        // Installed: v1.1.1 (Build 72), Remote: v1.1.9 (Build 73)
        val isAvailableFrom72 = appUpdateManager.isUpdateAvailable(
            currentVersionCode = 72,
            currentVersionName = "1.1.1",
            remoteVersionCode = 73,
            remoteVersionName = "1.1.9"
        )
        assertTrue("Newer remote versionCode (73) over 72 must trigger updateAvailable", isAvailableFrom72)

        val isAvailableFrom71 = appUpdateManager.isUpdateAvailable(
            currentVersionCode = 71,
            currentVersionName = "1.0.8",
            remoteVersionCode = 73,
            remoteVersionName = "1.1.9"
        )
        assertTrue("Newer remote versionCode (73) over 71 must trigger updateAvailable", isAvailableFrom71)
    }

    @Test
    fun `test same version detection returns up to date`() {
        // Installed: v1.1.9 (Build 73), Remote: v1.1.9 (Build 73)
        val isAvailable = appUpdateManager.isUpdateAvailable(
            currentVersionCode = 73,
            currentVersionName = "1.1.9",
            remoteVersionCode = 73,
            remoteVersionName = "1.1.9"
        )
        assertFalse("Same remote versionCode must report up to date (no update)", isAvailable)
    }

    @Test
    fun `test older version detection rejects downgrade`() {
        // Installed: v1.1.9 (Build 73), Remote: v1.1.1 (Build 72)
        val isAvailable = appUpdateManager.isUpdateAvailable(
            currentVersionCode = 73,
            currentVersionName = "1.1.9",
            remoteVersionCode = 72,
            remoteVersionName = "1.1.1"
        )
        assertFalse("Older remote versionCode must be rejected as an update", isAvailable)
    }

    @Test
    fun `test stale downloaded APK matching installed version code is rejected`() {
        // The downloaded APK has versionCode 72, which is <= installed versionCode 73
        val mockApkFile = mockk<File>(relaxed = true)
        every { mockApkFile.absolutePath } returns "/fake/cache/LofiQ.apk"

        val archivePackageInfo = PackageInfo().apply {
            packageName = "com.sargamify.app"
            @Suppress("DEPRECATION")
            versionCode = 72
        }
        every { mockPackageManager.getPackageArchiveInfo("/fake/cache/LofiQ.apk", 0) } returns archivePackageInfo

        // When installed version is 73, an APK with versionCode 72 MUST be rejected to prevent infinite loop
        val isValid = appUpdateManager.verifyApkPackage(
            context = mockContext,
            apkFile = mockApkFile,
            expectedPackageName = "com.sargamify.app",
            expectedVersionCode = 73,
            minVersionCode = 73L
        )
        assertFalse("Downloaded APK with equal or lower version code must fail verification", isValid)
    }

    @Test
    fun `test genuine newer downloaded APK passes verification`() {
        val mockApkFile = mockk<File>(relaxed = true)
        every { mockApkFile.absolutePath } returns "/fake/cache/LofiQ.apk"

        val certBytes = "TEST_VALID_CERT".toByteArray()
        val certHash = java.security.MessageDigest.getInstance("SHA-256")
            .digest(certBytes)
            .joinToString("") { "%02x".format(it) }
        val mockSig = mockk<android.content.pm.Signature> {
            every { toByteArray() } returns certBytes
        }

        val archivePackageInfo = PackageInfo().apply {
            packageName = "com.sargamify.app"
            @Suppress("DEPRECATION")
            versionCode = 73
            @Suppress("DEPRECATION")
            signatures = arrayOf(mockSig)
        }
        every { mockPackageManager.getPackageArchiveInfo("/fake/cache/LofiQ.apk", any<Int>()) } returns archivePackageInfo
        every { mockPackageManager.getPackageInfo("com.sargamify.app", any<Int>()) } returns archivePackageInfo
        appUpdateManager.trustedSignerSha256s = setOf(certHash)

        val isValid = appUpdateManager.verifyApkPackage(
            context = mockContext,
            apkFile = mockApkFile,
            expectedPackageName = "com.sargamify.app",
            expectedVersionCode = 73,
            minVersionCode = 72L
        )
        assertTrue("Downloaded APK with higher version code matching expected and signer must pass", isValid)
    }

    @Test
    fun `test foreign package name in downloaded APK is rejected`() {
        val mockApkFile = mockk<File>(relaxed = true)
        every { mockApkFile.absolutePath } returns "/fake/cache/Malicious.apk"

        val archivePackageInfo = PackageInfo().apply {
            packageName = "com.other.app"
            @Suppress("DEPRECATION")
            versionCode = 70
        }
        every { mockPackageManager.getPackageArchiveInfo("/fake/cache/Malicious.apk", 0) } returns archivePackageInfo

        val isValid = appUpdateManager.verifyApkPackage(
            context = mockContext,
            apkFile = mockApkFile,
            expectedPackageName = "com.sargamify.app",
            expectedVersionCode = 70
        )
        assertFalse("APK with mismatching package name must be rejected", isValid)
    }

    @Test
    fun `test semantic version comparator handles standard and edge formats`() {
        assertEquals(1, appUpdateManager.compareSemanticVersions("1.0.7", "1.0.6"))
        assertEquals(0, appUpdateManager.compareSemanticVersions("1.0.7", "1.0.7"))
        assertEquals(-1, appUpdateManager.compareSemanticVersions("1.0.6", "1.0.7"))
        assertEquals(1, appUpdateManager.compareSemanticVersions("1.1.0", "1.0.9"))
        assertEquals(0, appUpdateManager.compareSemanticVersions("1.0.7-beta", "1.0.7"))
    }
}
