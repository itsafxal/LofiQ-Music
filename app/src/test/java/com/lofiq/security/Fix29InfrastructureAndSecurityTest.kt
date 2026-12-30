package com.lofiq.security

import android.content.Context
import android.util.Log
import com.lofiq.core.security.FirebaseConfigValidator
import com.lofiq.core.security.SecurityRedactor
import com.lofiq.core.update.AppUpdateManager
import com.lofiq.core.update.EndpointType
import com.lofiq.core.update.MetadataValidationException
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class Fix29InfrastructureAndSecurityTest {

    private lateinit var tempDir: File

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.i(any(), any()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.e(any(), any<String>()) } returns 0
        every { Log.e(any(), any<String>(), any()) } returns 0
        tempDir = Files.createTempDirectory("lofiq_fix29_infra").toFile()
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
        unmockkAll()
    }

    @Test
    fun `FirebaseConfigValidator rejects missing, malformed, placeholder, and wrong-package configs`() {
        assertTrue(FirebaseConfigValidator.validateJson(null) is FirebaseConfigValidator.ValidationResult.Invalid)
        assertTrue(FirebaseConfigValidator.validateJson("  ") is FirebaseConfigValidator.ValidationResult.Invalid)
        assertTrue(FirebaseConfigValidator.validateJson("{bad json") is FirebaseConfigValidator.ValidationResult.Invalid)

        val exampleConfig = """
            {
              "project_info": {
                "project_number": "123456789000",
                "project_id": "your-firebase-project-id"
              },
              "client": [
                {
                  "client_info": {
                    "mobilesdk_app_id": "1:123456789000:android:abcdef0123456789abcdef",
                    "android_client_info": { "package_name": "com.sargamify.app" }
                  },
                  "oauth_client": [
                    {
                      "client_id": "123456789000-exampleclientid1.apps.googleusercontent.com",
                      "client_type": 1,
                      "android_info": {
                        "package_name": "com.sargamify.app",
                        "certificate_hash": "0000000000000000000000000000000000000000"
                      }
                    }
                  ],
                  "api_key": [ { "current_key": "AIzaSy_YOUR_DUMMY_FIREBASE_API_KEY_HERE" } ]
                }
              ]
            }
        """.trimIndent()
        val exampleRes = FirebaseConfigValidator.validateJson(exampleConfig)
        assertTrue(exampleRes is FirebaseConfigValidator.ValidationResult.Invalid)
        val reasons = (exampleRes as FirebaseConfigValidator.ValidationResult.Invalid).reasons
        assertTrue(reasons.size >= 4)

        val wrongPkg = """
            {
              "project_info": { "project_number": "998877665544", "project_id": "lofiq-test-synth" },
              "client": [
                {
                  "client_info": {
                    "mobilesdk_app_id": "1:998877665544:android:9988776655443322",
                    "android_client_info": { "package_name": "com.other.musicapp" }
                  },
                  "api_key": [ { "current_key": "TestFixtureKeyWithSufficientLength012345" } ]
                }
              ]
            }
        """.trimIndent()
        val wrongPkgRes = FirebaseConfigValidator.validateJson(wrongPkg)
        assertTrue(wrongPkgRes is FirebaseConfigValidator.ValidationResult.Invalid)
    }

    @Test
    fun `FirebaseConfigValidator accepts complete synthetic configuration for com sargamify app`() {
        val validSynthetic = """
            {
              "project_info": {
                "project_number": "998877665544",
                "project_id": "lofiq-music-fixture",
                "storage_bucket": "lofiq-music-fixture.firebasestorage.app"
              },
              "client": [
                {
                  "client_info": {
                    "mobilesdk_app_id": "1:998877665544:android:1122334455667788",
                    "android_client_info": { "package_name": "com.sargamify.app" }
                  },
                  "oauth_client": [
                    {
                      "client_id": "998877665544-androidtest01.apps.googleusercontent.com",
                      "client_type": 1,
                      "android_info": {
                        "package_name": "com.sargamify.app",
                        "certificate_hash": "6231bd272c05446d273eb041a20d46cba0e90884"
                      }
                    },
                    {
                      "client_id": "998877665544-webtest01.apps.googleusercontent.com",
                      "client_type": 3
                    }
                  ],
                  "api_key": [
                    { "current_key": "SyntheticTestFixtureKeyValue0123456789ABC" }
                  ]
                }
              ]
            }
        """.trimIndent()

        val result = FirebaseConfigValidator.validateJson(validSynthetic)
        assertTrue(result is FirebaseConfigValidator.ValidationResult.Valid)
        val valid = result as FirebaseConfigValidator.ValidationResult.Valid
        assertEquals("lofiq-music-fixture", valid.projectId)
        assertTrue(valid.hasAndroidOAuthClient)
        assertTrue(valid.hasWebOAuthClient)
    }

    @Test
    fun `AppUpdateManager preserves production cert pin and resolves relative and redirected OTA URLs safely`() {
        assertEquals(
            "9b327e56f77912c15438c7087de424052098fe90142d01484056e446e2a941a8",
            AppUpdateManager.PRODUCTION_CERT_SHA256
        )

        val mgr = AppUpdateManager(OkHttpClient())
        assertEquals(
            "https://www.lofiq.in/downloads/LofiQ.apk",
            mgr.resolveMetadataApkUrl("/downloads/LofiQ.apk", AppUpdateManager.PRIMARY_ENDPOINT)
        )
        assertEquals(
            "https://mybackuplofiq.netlify.app/downloads/LofiQ.apk",
            mgr.resolveMetadataApkUrl("/downloads/LofiQ.apk", AppUpdateManager.SECONDARY_ENDPOINT)
        )

        val validPayload = """
            {
              "versionCode": 99,
              "versionName": "1.2.2",
              "apkUrl": "/downloads/LofiQ.apk",
              "checksum": "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
            }
        """.trimIndent()
        val info = mgr.parseAndValidateMetadata(
            validPayload,
            AppUpdateManager.SECONDARY_ENDPOINT,
            currentVersionCode = 74,
            channel = "android"
        )
        assertEquals("https://mybackuplofiq.netlify.app/downloads/LofiQ.apk", info.apkUrl)
        assertTrue(info.hasUpdate)

        assertThrows(MetadataValidationException::class.java) {
            mgr.parseAndValidateMetadata(
                """{"versionCode":99,"versionName":"1.2.2","apkUrl":"http://www.lofiq.in/downloads/LofiQ.apk","checksum":"e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"}""",
                AppUpdateManager.PRIMARY_ENDPOINT,
                channel = "android"
            )
        }
    }

    @Test
    fun `AppUpdateManager rejects off-host HTTP redirects during OTA APK download`() {
        val redirectedClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val redirectedReq = chain.request().newBuilder()
                    .url("https://evil.untrusted.example/payload.apk")
                    .build()
                okhttp3.Response.Builder()
                    .request(redirectedReq)
                    .protocol(okhttp3.Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(
                        okhttp3.ResponseBody.create(
                            null,
                            "malicious"
                        )
                    )
                    .build()
            }
            .build()
        val mgr = AppUpdateManager(redirectedClient)
        val outApk = File(tempDir, "redirect.apk")
        val result = mgr.executeApkDownload(
            url = AppUpdateManager.PRIMARY_DEFAULT_APK_URL,
            destinationFile = outApk,
            expectedEndpoint = AppUpdateManager.PRIMARY_ENDPOINT,
            onProgress = {}
        )
        assertTrue("Untrusted redirect target must fail closed", result.isFailure)
        assertTrue(result.exceptionOrNull() is SecurityException)
        assertFalse(outApk.exists())
    }

    @Test
    fun `SecurityRedactor scrubs Authorization, cookies, query keys, emails, and UIDs`() {
        val raw = "GET https://example.com?key=AIzaSyTestSecretKey&token=abc123 Cookie: SAPISID=xyz; sp_dc=sec Authorization: Bearer tok123 userId=uid_987654 listener@example.org"
        val clean = SecurityRedactor.redactForLog(raw)
        assertFalse(clean.contains("AIzaSyTestSecretKey"))
        assertFalse(clean.contains("tok123"))
        assertFalse(clean.contains("uid_987654"))
        assertFalse(clean.contains("listener@example.org"))
        assertTrue(clean.contains("[REDACTED]"))
    }
}
