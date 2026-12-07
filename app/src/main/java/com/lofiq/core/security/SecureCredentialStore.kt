package com.lofiq.core.security

import android.content.Context
import androidx.annotation.VisibleForTesting
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import com.lofiq.core.common.DispatcherProvider
import com.lofiq.core.common.LofiQLogger
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.Base64
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Operational security status exposed to repositories and UI reconnect banners.
 * Never leaks secrets or raw stack traces.
 */
enum class SecureStorageStatus {
    HEALTHY,
    KEYSTORE_UNAVAILABLE,
    REAUTH_REQUIRED
}

/**
 * Centralized encrypted credential store backed by AndroidKeyStore AES-256-GCM.
 *
 * Security invariants:
 * - Zero hardcoded keys.
 * - Unique 12-byte random IV generated per write.
 * - Authenticated Associated Data (AAD) binds each ciphertext to its logical key name.
 * - Fail-closed: never stores or falls back to plaintext when encryption/decryption fails.
 * - Supports verified, idempotent migration from legacy plaintext storage, deleting legacy
 *   plaintext ONLY after successful encrypted write AND read-back decryption verification.
 */
@Singleton
class SecureCredentialStore @VisibleForTesting internal constructor(
    private val dataStore: DataStore<Preferences>,
    private val cipher: AesGcmCipher,
    private val dispatchers: DispatcherProvider
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        dispatchers: DispatcherProvider
    ) : this(
        dataStore = PreferenceDataStoreFactory.create(
            scope = CoroutineScope(dispatchers.io + SupervisorJob()),
            produceFile = { context.preferencesDataStoreFile(DATASTORE_FILE_NAME) }
        ),
        cipher = AndroidKeyStoreAesGcmCipher(),
        dispatchers = dispatchers
    )

    companion object {
        const val DATASTORE_FILE_NAME = "lofiq_secure_credentials"
        private const val ENVELOPE_PREFIX = "enc:v1:"
        private const val MIGRATION_PREFIX = "__migrated_v1_"

        private val jvmTestInstances = java.util.Collections.synchronizedMap(LinkedHashMap<String, SecureCredentialStore>())

        @VisibleForTesting
        internal fun getOrCreateForJvmTest(
            context: Context,
            dispatchers: DispatcherProvider
        ): SecureCredentialStore {
            val baseDir = runCatching { context.filesDir }
                .getOrNull()
                ?.takeIf { runCatching { !it.path.isNullOrBlank() }.getOrDefault(false) }
                ?: kotlin.io.path.createTempDirectory("lofiq_jvm_sec_test_${System.identityHashCode(context)}").toFile()
            val dsDir = java.io.File(baseDir, "datastore").apply { mkdirs() }
            val file = java.io.File(dsDir, "$DATASTORE_FILE_NAME.preferences_pb")
            val key = runCatching { file.canonicalPath }.getOrElse { file.path }
            return jvmTestInstances.getOrPut(key) {
                SecureCredentialStore(
                    dataStore = PreferenceDataStoreFactory.create(
                        scope = CoroutineScope(dispatchers.io + SupervisorJob()),
                        produceFile = { file }
                    ),
                    cipher = JvmTestAesGcmCipher(),
                    dispatchers = dispatchers
                )
            }
        }
    }

    private val storeMutex = Mutex()
    private val inMemoryCache = LinkedHashMap<String, String>()

    private val _status = MutableStateFlow(SecureStorageStatus.HEALTHY)
    val status: StateFlow<SecureStorageStatus> = _status.asStateFlow()

    /**
     * Encrypts and persists [value] under [keyName]. Throws [SecureStorageException] if
     * AndroidKeyStore is unavailable or invalidated, without ever writing plaintext.
     */
    suspend fun putSecret(keyName: String, value: String) = withContext(dispatchers.io) {
        if (value.isBlank()) {
            removeSecret(keyName)
            return@withContext
        }
        storeMutex.withLock {
            try {
                val encrypted = encryptToEnvelope(keyName, value)
                val prefKey = stringPreferencesKey(keyName)
                dataStore.edit { prefs ->
                    prefs[prefKey] = encrypted
                }
                inMemoryCache[keyName] = value
                _status.value = SecureStorageStatus.HEALTHY
            } catch (e: SecureStorageException) {
                if (e is SecureStorageException.KeyInvalidated) {
                    // Key was permanently invalidated by OS; reset key once and fail closed on old data
                    cipher.resetKey()
                    _status.value = SecureStorageStatus.REAUTH_REQUIRED
                } else {
                    _status.value = SecureStorageStatus.KEYSTORE_UNAVAILABLE
                }
                LofiQLogger.e(LofiQLogger.Category.APP, "[SECURITY] Failed encrypting credential '$keyName': ${e.javaClass.simpleName}")
                throw e
            }
        }
    }

    /**
     * Reads and decrypts [keyName]. If stored ciphertext is corrupted or key invalidated,
     * removes ONLY the unreadable credential entry, sets [SecureStorageStatus.REAUTH_REQUIRED],
     * and returns null instead of crashing the application.
     */
    suspend fun getSecret(keyName: String): String? = withContext(dispatchers.io) {
        storeMutex.withLock {
            inMemoryCache[keyName]?.let { return@withLock it }

            val prefs = readPreferencesSafely() ?: return@withLock null
            val rawEnvelope = prefs[stringPreferencesKey(keyName)] ?: return@withLock null
            if (!rawEnvelope.startsWith(ENVELOPE_PREFIX)) {
                // Reject any unexpected non-encrypted value (fail-closed)
                quarantineCorruptedEntryLocked(keyName)
                _status.value = SecureStorageStatus.REAUTH_REQUIRED
                return@withLock null
            }

            return@withLock try {
                val decrypted = decryptFromEnvelope(keyName, rawEnvelope)
                inMemoryCache[keyName] = decrypted
                decrypted
            } catch (e: SecureStorageException.KeyInvalidated) {
                LofiQLogger.w(LofiQLogger.Category.APP, "[SECURITY] Master key invalidated while reading '$keyName'; requiring re-auth")
                quarantineCorruptedEntryLocked(keyName)
                cipher.resetKey()
                _status.value = SecureStorageStatus.REAUTH_REQUIRED
                null
            } catch (e: SecureStorageException.CorruptedCiphertext) {
                LofiQLogger.w(LofiQLogger.Category.APP, "[SECURITY] Corrupted ciphertext detected for '$keyName'; requiring re-auth")
                quarantineCorruptedEntryLocked(keyName)
                _status.value = SecureStorageStatus.REAUTH_REQUIRED
                null
            } catch (e: SecureStorageException.KeystoreUnavailable) {
                LofiQLogger.e(LofiQLogger.Category.APP, "[SECURITY] Keystore unavailable reading '$keyName'")
                _status.value = SecureStorageStatus.KEYSTORE_UNAVAILABLE
                null
            }
        }
    }

    suspend fun removeSecret(keyName: String) = withContext(dispatchers.io) {
        storeMutex.withLock {
            inMemoryCache.remove(keyName)
            dataStore.edit { prefs ->
                prefs.remove(stringPreferencesKey(keyName))
            }
        }
    }

    /**
     * Safe, verified, idempotent migration from legacy plaintext storage into encrypted storage.
     *
     * Flow:
     * 1. If [legacyReader] yields blank -> marks migration done (no legacy secret present).
     * 2. If encrypted key already exists & decrypts -> marks done and cleans legacy plaintext.
     * 3. Otherwise encrypts legacy value, writes to encrypted store, reads back and verifies exact
     *    decrypted equality BEFORE invoking [legacyRemover] or persisting migration marker.
     *
     * Returns true if encrypted secret is verified present (or none needed migration), false if
     * encryption/verification failed (leaving legacy data untouched for safe retry or explicit handling).
     */
    suspend fun migrateLegacySecret(
        migrationId: String,
        keyName: String,
        legacyReader: suspend () -> String?,
        legacyRemover: suspend () -> Unit
    ): Boolean = withContext(dispatchers.io) {
        storeMutex.withLock {
            val migrationKey = booleanPreferencesKey("$MIGRATION_PREFIX$migrationId")
            val prefs = readPreferencesSafely() ?: emptyPreferences()

            if (prefs[migrationKey] == true) {
                return@withLock true
            }

            // If encrypted store already holds a valid readable secret (e.g. crash right after encrypt
            // before legacy cleanup / marker write), verify read-back, then finish cleanup idempotently.
            val existingEnvelope = prefs[stringPreferencesKey(keyName)]
            if (!existingEnvelope.isNullOrBlank() && existingEnvelope.startsWith(ENVELOPE_PREFIX)) {
                val readBack = runCatching { decryptFromEnvelope(keyName, existingEnvelope) }.getOrNull()
                if (!readBack.isNullOrBlank()) {
                    inMemoryCache[keyName] = readBack
                    runCatching { legacyRemover() }
                    dataStore.edit { it[migrationKey] = true }
                    _status.value = SecureStorageStatus.HEALTHY
                    return@withLock true
                }
            }

            val legacyValue = runCatching { legacyReader() }.getOrNull()?.takeIf { it.isNotBlank() }
            if (legacyValue == null) {
                dataStore.edit { it[migrationKey] = true }
                return@withLock true
            }

            return@withLock try {
                val encrypted = encryptToEnvelope(keyName, legacyValue)
                val prefKey = stringPreferencesKey(keyName)
                dataStore.edit { it[prefKey] = encrypted }

                // Step 4: Verify encrypted data can be read and decrypted accurately BEFORE deleting legacy plaintext
                val persistedEnvelope = readPreferencesSafely()?.get(prefKey)
                val verifiedPlaintext = persistedEnvelope
                    ?.takeIf { it.startsWith(ENVELOPE_PREFIX) }
                    ?.let { decryptFromEnvelope(keyName, it) }

                if (verifiedPlaintext != legacyValue) {
                    LofiQLogger.e(LofiQLogger.Category.APP, "[SECURITY] Migration verification mismatch for '$migrationId'; preserving legacy state")
                    false
                } else {
                    inMemoryCache[keyName] = verifiedPlaintext
                    // Step 5: Remove legacy plaintext ONLY after verified read-back
                    legacyRemover()
                    // Step 6: Persist completed migration state
                    dataStore.edit { it[migrationKey] = true }
                    _status.value = SecureStorageStatus.HEALTHY
                    LofiQLogger.i(LofiQLogger.Category.APP, "[SECURITY] Migrated credential '$migrationId' to encrypted storage")
                    true
                }
            } catch (e: SecureStorageException) {
                _status.value = if (e is SecureStorageException.KeyInvalidated) {
                    SecureStorageStatus.REAUTH_REQUIRED
                } else {
                    SecureStorageStatus.KEYSTORE_UNAVAILABLE
                }
                LofiQLogger.e(LofiQLogger.Category.APP, "[SECURITY] Credential migration deferred/failed for '$migrationId': ${e.javaClass.simpleName}")
                false
            }
        }
    }

    /**
     * Marks a migration complete/reset on explicit sign-out so previous credentials cannot linger.
     */
    suspend fun clearAllForNamespace(keyNames: List<String>) = withContext(dispatchers.io) {
        storeMutex.withLock {
            keyNames.forEach { inMemoryCache.remove(it) }
            dataStore.edit { prefs ->
                keyNames.forEach { prefs.remove(stringPreferencesKey(it)) }
            }
        }
    }

    private fun encryptToEnvelope(keyName: String, plaintext: String): String {
        val rawBytes = cipher.encrypt(
            plaintext = plaintext.toByteArray(Charsets.UTF_8),
            associatedData = keyName.toByteArray(Charsets.UTF_8)
        )
        return ENVELOPE_PREFIX + Base64.getEncoder().encodeToString(rawBytes)
    }

    private fun decryptFromEnvelope(keyName: String, envelope: String): String {
        val b64 = envelope.removePrefix(ENVELOPE_PREFIX)
        val rawBytes = try {
            Base64.getDecoder().decode(b64)
        } catch (e: IllegalArgumentException) {
            throw SecureStorageException.CorruptedCiphertext("Malformed base64 envelope", e)
        }
        val plainBytes = cipher.decrypt(
            payload = rawBytes,
            associatedData = keyName.toByteArray(Charsets.UTF_8)
        )
        return String(plainBytes, Charsets.UTF_8)
    }

    private suspend fun readPreferencesSafely(): Preferences? {
        return try {
            dataStore.data
                .catch { ex ->
                    if (ex is IOException) emit(emptyPreferences()) else throw ex
                }
                .first()
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun quarantineCorruptedEntryLocked(keyName: String) {
        inMemoryCache.remove(keyName)
        runCatching {
            dataStore.edit { it.remove(stringPreferencesKey(keyName)) }
        }
    }
}
