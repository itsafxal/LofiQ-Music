package com.lofiq.security

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.lofiq.auth.AuthRepository
import com.lofiq.core.common.DispatcherProvider
import com.lofiq.core.fcm.LofiQFirebaseMessagingService
import com.lofiq.core.security.AesGcmCipher
import com.lofiq.core.security.SecureCredentialStore
import com.lofiq.core.security.SecureStorageException
import com.lofiq.core.security.SecureStorageStatus
import com.lofiq.data.spotify.SpotifyAccount
import com.lofiq.data.spotify.SpotifyAuthRepository
import com.lofiq.data.spotify.SpotifyTokenManager
import com.lofiq.data.spotify.SpotifyWebClient
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.file.Files
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

@OptIn(ExperimentalCoroutinesApi::class)
class SecureCredentialStoreAndMigrationTest {

    private val testDispatcher = UnconfinedTestDispatcher()
    private val testDispatchers = object : DispatcherProvider {
        override val main: CoroutineDispatcher = testDispatcher
        override val io: CoroutineDispatcher = testDispatcher
        override val default: CoroutineDispatcher = testDispatcher
        override val unconfined: CoroutineDispatcher = testDispatcher
    }

    private lateinit var tempDir: File
    private lateinit var jcaCipher: InMemoryJcaAesGcmCipher

    /**
     * Real JCA AES-256-GCM cipher implementing [AesGcmCipher] for JVM regression testing
     * without hardcoding or bypassing cryptographic operations.
     */
    private class InMemoryJcaAesGcmCipher : AesGcmCipher {
        private val random = SecureRandom()
        private var key: SecretKey = generateKey()
        var failWithUnavailable = false
        var failWithInvalidated = false
        val observedNonces = mutableListOf<ByteArray>()

        private fun generateKey(): SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

        override fun encrypt(plaintext: ByteArray, associatedData: ByteArray): ByteArray {
            if (failWithInvalidated) throw SecureStorageException.KeyInvalidated("Simulated invalidated key")
            if (failWithUnavailable) throw SecureStorageException.KeystoreUnavailable("Simulated keystore error")
            val iv = ByteArray(12).also { random.nextBytes(it) }
            observedNonces.add(iv)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
            if (associatedData.isNotEmpty()) cipher.updateAAD(associatedData)
            val encrypted = cipher.doFinal(plaintext)
            return ByteBuffer.allocate(2 + iv.size + encrypted.size)
                .put(1.toByte())
                .put(iv.size.toByte())
                .put(iv)
                .put(encrypted)
                .array()
        }

        override fun decrypt(payload: ByteArray, associatedData: ByteArray): ByteArray {
            if (failWithInvalidated) throw SecureStorageException.KeyInvalidated("Simulated invalidated key")
            if (failWithUnavailable) throw SecureStorageException.KeystoreUnavailable("Simulated keystore error")
            val buffer = ByteBuffer.wrap(payload)
            val version = buffer.get()
            if (version != 1.toByte()) throw SecureStorageException.CorruptedCiphertext("Bad version")
            val ivLen = buffer.get().toInt() and 0xFF
            val iv = ByteArray(ivLen).also { buffer.get(it) }
            val ct = ByteArray(buffer.remaining()).also { buffer.get(it) }
            return try {
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
                if (associatedData.isNotEmpty()) cipher.updateAAD(associatedData)
                cipher.doFinal(ct)
            } catch (e: Exception) {
                throw SecureStorageException.CorruptedCiphertext("AEAD auth failed", e)
            }
        }

        override fun resetKey() {
            key = generateKey()
        }
    }

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any(), any()) } returns 0
        every { Log.i(any(), any()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.w(any(), any<String>(), any()) } returns 0
        every { Log.e(any(), any<String>()) } returns 0
        every { Log.e(any(), any<String>(), any()) } returns 0
        tempDir = Files.createTempDirectory("lofiq_sec_test").toFile()
        jcaCipher = InMemoryJcaAesGcmCipher()
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
        unmockkAll()
    }

    private fun createDataStore(name: String): DataStore<Preferences> {
        return PreferenceDataStoreFactory.create(
            scope = CoroutineScope(testDispatcher + SupervisorJob()),
            produceFile = { File(tempDir, "$name.preferences_pb") }
        )
    }

    @Test
    fun `encrypt decrypt roundtrip uses unique random nonces and hides plaintext on disk`() = runTest {
        val storeFile = File(tempDir, "secure_creds.preferences_pb")
        val ds = PreferenceDataStoreFactory.create(
            scope = CoroutineScope(testDispatcher + SupervisorJob()),
            produceFile = { storeFile }
        )
        val store = SecureCredentialStore(ds, jcaCipher, testDispatchers)

        val secretA = "SAPISID=synthetic_sapisid_12345; SID=synthetic_sid_999"
        store.putSecret("ytm_cookie", secretA)
        store.removeSecret("ytm_cookie")
        store.putSecret("ytm_cookie", secretA)

        // Fresh read bypassing cache
        val coldStore = SecureCredentialStore(ds, jcaCipher, testDispatchers)
        assertEquals(secretA, coldStore.getSecret("ytm_cookie"))

        // Verify unique nonces per encryption
        assertEquals(2, jcaCipher.observedNonces.size)
        assertFalse(jcaCipher.observedNonces[0].contentEquals(jcaCipher.observedNonces[1]))

        // Verify plaintext NEVER appears anywhere in underlying protobuf file
        val rawDiskText = storeFile.readBytes().toString(Charsets.UTF_8)
        assertFalse("Plaintext cookie must never appear on disk", rawDiskText.contains("synthetic_sapisid_12345"))
        assertTrue("Encrypted envelope prefix must be present", rawDiskText.contains("enc:v1:"))
    }

    @Test
    fun `keystore unavailability fails closed without plaintext fallback`() = runTest {
        val ds = createDataStore("fail_closed_store")
        val store = SecureCredentialStore(ds, jcaCipher, testDispatchers)
        jcaCipher.failWithUnavailable = true

        var threw = false
        try {
            store.putSecret("ytm_cookie", "SAPISID=secret_value")
        } catch (_: SecureStorageException.KeystoreUnavailable) {
            threw = true
        }

        assertTrue("Expected KeystoreUnavailable to fail closed", threw)
        assertEquals(SecureStorageStatus.KEYSTORE_UNAVAILABLE, store.status.value)
        assertNull("Plaintext must NEVER be stored as fallback", ds.data.first()[stringPreferencesKey("ytm_cookie")])
    }

    @Test
    fun `corrupted ciphertext or tampered envelope fails safely and sets reauth required`() = runTest {
        val ds = createDataStore("corrupt_store")
        val store = SecureCredentialStore(ds, jcaCipher, testDispatchers)
        store.putSecret("spotify_cookie", "sp_dc=synthetic_spotify_token_value")

        // Corrupt stored ciphertext directly
        ds.edit { prefs ->
            prefs[stringPreferencesKey("spotify_cookie")] = "enc:v1:AAAA_CORRUPTED_CIPHERTEXT_BBBB"
        }

        val coldStore = SecureCredentialStore(ds, jcaCipher, testDispatchers)
        val result = coldStore.getSecret("spotify_cookie")

        assertNull("Corrupted ciphertext must fail closed returning null", result)
        assertEquals(SecureStorageStatus.REAUTH_REQUIRED, coldStore.status.value)
        assertNull("Quarantined corrupted entry must be cleared", ds.data.first()[stringPreferencesKey("spotify_cookie")])
    }

    @Test
    fun `legacy YTM credential migration verifies read-back before removing plaintext and handles interruption`() = runTest {
        val legacyDs = createDataStore("legacy_ytm")
        val secureDs = createDataStore("secure_ytm")

        legacyDs.edit { prefs ->
            prefs[stringPreferencesKey("auth_cookies")] = "SAPISID=legacy_sapisid_abc; SID=legacy_sid"
            prefs[stringPreferencesKey("user_name")] = "Test Listener"
            prefs[stringPreferencesKey("user_email")] = "listener@example.com"
            prefs[stringPreferencesKey("user_channel_id")] = "UC_TEST_123"
            prefs[booleanPreferencesKey("is_logged_in")] = true
        }

        val secureStore = SecureCredentialStore(secureDs, jcaCipher, testDispatchers)
        val repo = AuthRepository(
            context = mockk(relaxed = true),
            okHttpClient = OkHttpClient(),
            json = Json { ignoreUnknownKeys = true },
            dispatchers = testDispatchers,
            dataStore = legacyDs,
            secureCredentialStore = secureStore
        )

        val restoredCookies = repo.getCookies()
        assertEquals("SAPISID=legacy_sapisid_abc; SID=legacy_sid", restoredCookies)

        // Legacy plaintext secret keys must be wiped after verified migration
        val postMigrationLegacy = legacyDs.data.first()
        assertNull("Plaintext auth_cookies must be deleted post-migration", postMigrationLegacy[stringPreferencesKey("auth_cookies")])
        assertNull("Plaintext user_email must be deleted post-migration", postMigrationLegacy[stringPreferencesKey("user_email")])
        assertNull("Plaintext user_channel_id must be deleted post-migration", postMigrationLegacy[stringPreferencesKey("user_channel_id")])
        assertEquals(true, postMigrationLegacy[booleanPreferencesKey("is_logged_in")])

        // User account still exposes authenticated profile seamlessly
        val account = repo.userAccount.first()
        assertTrue(account.isLoggedIn)
        assertEquals("listener@example.com", account.email)
        assertEquals("UC_TEST_123", account.channelId)

        // Idempotence: second migration attempt preserves encrypted credentials safely
        repo.ensureInitializedAndMigrated()
        assertEquals("SAPISID=legacy_sapisid_abc; SID=legacy_sid", repo.getCookies())
    }

    @Test
    fun `failed migration preserves legacy plaintext rather than destroying user session`() = runTest {
        val legacyDs = createDataStore("legacy_fail")
        val secureDs = createDataStore("secure_fail")
        legacyDs.edit { prefs ->
            prefs[stringPreferencesKey("auth_cookies")] = "SAPISID=keep_safe_on_fail"
        }

        jcaCipher.failWithUnavailable = true
        val secureStore = SecureCredentialStore(secureDs, jcaCipher, testDispatchers)
        val migrated = secureStore.migrateLegacySecret(
            migrationId = "fail_case",
            keyName = "ytm_session_cookies",
            legacyReader = { legacyDs.data.first()[stringPreferencesKey("auth_cookies")] },
            legacyRemover = { legacyDs.edit { it.remove(stringPreferencesKey("auth_cookies")) } }
        )

        assertFalse(migrated)
        assertEquals("SAPISID=keep_safe_on_fail", legacyDs.data.first()[stringPreferencesKey("auth_cookies")])
    }

    @Test
    fun `YTM and Spotify sessions remain independent on signOut`() = runTest {
        val secureDs = createDataStore("shared_secure")
        val ytmLegacyDs = createDataStore("ytm_ds")
        val spotifyLegacyDs = createDataStore("spotify_ds")
        val secureStore = SecureCredentialStore(secureDs, jcaCipher, testDispatchers)

        val mockWebClient = mockk<SpotifyWebClient>(relaxed = true)
        coEvery { mockWebClient.fetchUserProfile(any()) } returns SpotifyAccount(
            name = "Spotify Listener",
            email = "sp@example.com",
            id = "sp_user_1",
            isLoggedIn = true
        )
        val mockTokenManager = mockk<SpotifyTokenManager>(relaxed = true)
        every { mockTokenManager.extractSpDc(any()) } answers { firstArg<String>().substringAfter("sp_dc=").substringBefore(";") }

        val ytmRepo = AuthRepository(
            context = mockk(relaxed = true),
            okHttpClient = OkHttpClient(),
            json = Json { ignoreUnknownKeys = true },
            dispatchers = testDispatchers,
            dataStore = ytmLegacyDs,
            secureCredentialStore = secureStore
        )
        val spotifyRepo = SpotifyAuthRepository(
            context = mockk(relaxed = true),
            songDao = mockk(relaxed = true),
            favoriteDao = mockk(relaxed = true),
            playlistDao = mockk(relaxed = true),
            musicRepository = mockk(relaxed = true),
            spotifyImportHelper = mockk(relaxed = true),
            tokenManager = mockTokenManager,
            spotifyWebClient = mockWebClient,
            dispatchers = testDispatchers,
            dataStore = spotifyLegacyDs,
            secureCredentialStore = secureStore
        )

        ytmRepo.saveCookiesAndSyncProfile("SAPISID=ytm_secret_abc; SID=ytm_sid")
        spotifyRepo.saveCookiesAndSyncProfile("sp_dc=synthetic_sp_dc_token_987654321")

        assertNotNull(ytmRepo.getCookies())
        assertNotNull(spotifyRepo.getCookies())

        // Disconnecting Spotify must NOT clear YouTube Music
        spotifyRepo.signOut()
        assertNull(spotifyRepo.getCookies())
        assertEquals("SAPISID=ytm_secret_abc; SID=ytm_sid", ytmRepo.getCookies())

        // Disconnecting YTM clears YTM secrets completely
        ytmRepo.signOut()
        assertNull(ytmRepo.getCookies())
        assertNull(secureStore.getSecret(AuthRepository.SECURE_KEY_YTM_COOKIES))
    }

    @Test
    fun `FCM legacy plaintext token migrates cleanly and deletes SharedPreferences key`() = runTest {
        val secureStore = SecureCredentialStore(createDataStore("fcm_sec"), jcaCipher, testDispatchers)
        val prefsMap = mutableMapOf<String, Any>("fcm_token" to "fcm_token_synthetic_123456")
        val mockEditor = mockk<SharedPreferences.Editor>(relaxed = true)
        val mockPrefs = mockk<SharedPreferences>(relaxed = true)
        val mockContext = mockk<Context>(relaxed = true)

        every { mockContext.getSharedPreferences("lofiq_fcm_prefs", Context.MODE_PRIVATE) } returns mockPrefs
        every { mockPrefs.getString("fcm_token", null) } answers { prefsMap["fcm_token"] as? String }
        every { mockPrefs.edit() } returns mockEditor
        every { mockEditor.remove(any()) } answers {
            prefsMap.remove(firstArg())
            mockEditor
        }
        every { mockEditor.apply() } returns Unit

        val ok = LofiQFirebaseMessagingService.migrateLegacyFcmToken(mockContext, secureStore)
        assertTrue(ok)
        assertFalse(prefsMap.containsKey("fcm_token"))
        assertEquals("fcm_token_synthetic_123456", secureStore.getSecret(LofiQFirebaseMessagingService.SECURE_KEY_FCM_TOKEN))
    }

    @Test
    fun `AuthRepository preserves logged-in flag during transient Keystore unavailability and recovers when Keystore returns`() = runTest {
        val legacyDs = createDataStore("transient_ytm_legacy")
        val secureDs = createDataStore("transient_ytm_secure")
        legacyDs.edit { prefs ->
            prefs[booleanPreferencesKey("is_logged_in")] = true
            prefs[stringPreferencesKey("auth_cookies")] = "SAPISID=transient_retry_sapisid; SID=transient_sid"
            prefs[stringPreferencesKey("user_email")] = "retry@example.com"
            prefs[stringPreferencesKey("user_channel_id")] = "UC_RETRY"
        }

        // First launch hits transient Keystore error
        jcaCipher.failWithUnavailable = true
        val secureStore = SecureCredentialStore(secureDs, jcaCipher, testDispatchers)
        val repo1 = AuthRepository(
            context = mockk(relaxed = true),
            okHttpClient = OkHttpClient(),
            json = Json { ignoreUnknownKeys = true },
            dispatchers = testDispatchers,
            dataStore = legacyDs,
            secureCredentialStore = secureStore
        )

        repo1.ensureInitializedAndMigrated()
        // Fail closed: encrypted cookies unavailable while Keystore down, zero plaintext fallback
        assertNull(repo1.getCookies())
        // Legacy plaintext and is_logged_in preserved for recovery once Keystore returns
        val prefsAfterFail = legacyDs.data.first()
        assertTrue(prefsAfterFail[booleanPreferencesKey("is_logged_in")] == true)
        assertEquals("SAPISID=transient_retry_sapisid; SID=transient_sid", prefsAfterFail[stringPreferencesKey("auth_cookies")])

        // Second attempt after Keystore recovers completes migration cleanly
        jcaCipher.failWithUnavailable = false
        val repo2 = AuthRepository(
            context = mockk(relaxed = true),
            okHttpClient = OkHttpClient(),
            json = Json { ignoreUnknownKeys = true },
            dispatchers = testDispatchers,
            dataStore = legacyDs,
            secureCredentialStore = secureStore
        )
        repo2.ensureInitializedAndMigrated()
        assertEquals("SAPISID=transient_retry_sapisid; SID=transient_sid", repo2.getCookies())
        assertTrue(repo2.userAccount.first().isLoggedIn)
        assertNull(legacyDs.data.first()[stringPreferencesKey("auth_cookies")])
    }
}
