package com.lofiq.core.security

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import java.nio.ByteBuffer
import java.security.KeyStore
import java.security.UnrecoverableKeyException
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Failure taxonomy for authenticated credential storage operations.
 * Storage operations never degrade silently to plaintext.
 */
sealed class SecureStorageException(message: String, cause: Throwable? = null) : Exception(message, cause) {
    class KeystoreUnavailable(message: String, cause: Throwable? = null) : SecureStorageException(message, cause)
    class KeyInvalidated(message: String, cause: Throwable? = null) : SecureStorageException(message, cause)
    class CorruptedCiphertext(message: String, cause: Throwable? = null) : SecureStorageException(message, cause)
}

/**
 * Abstraction over AES-256-GCM encryption/decryption so production code binds to
 * AndroidKeyStore while JVM unit tests can exercise real JCA AES-GCM without Android framework stubs.
 */
interface AesGcmCipher {
    @Throws(SecureStorageException::class)
    fun encrypt(plaintext: ByteArray, associatedData: ByteArray): ByteArray

    @Throws(SecureStorageException::class)
    fun decrypt(payload: ByteArray, associatedData: ByteArray): ByteArray

    fun resetKey()
}

/**
 * Hardware/TEE-backed AndroidKeyStore AES-256-GCM authenticated encryption engine.
 *
 * Wire format:
 *   [0]      = VERSION (1)
 *   [1]      = IV length in bytes (12)
 *   [2..13]  = Unique per-encryption GCM IV / nonce (12 bytes)
 *   [14..N]  = AES-GCM ciphertext + 128-bit authentication tag
 */
class AndroidKeyStoreAesGcmCipher(
    private val keyAlias: String = DEFAULT_KEY_ALIAS
) : AesGcmCipher {

    companion object {
        const val DEFAULT_KEY_ALIAS = "lofiq_credential_master_key_v1"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_TAG_BITS = 128
        private const val EXPECTED_IV_BYTES = 12
        private const val PAYLOAD_VERSION: Byte = 1
        private const val HEADER_BYTES = 2
    }

    private fun loadOrCreateKey(): SecretKey {
        return try {
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            val existing = keyStore.getKey(keyAlias, null) as? SecretKey
            if (existing != null) return existing

            val keyGen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
            val spec = KeyGenParameterSpec.Builder(
                keyAlias,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
                .build()
            keyGen.init(spec)
            keyGen.generateKey()
        } catch (e: KeyPermanentlyInvalidatedException) {
            throw SecureStorageException.KeyInvalidated("Keystore master key was invalidated", e)
        } catch (e: UnrecoverableKeyException) {
            throw SecureStorageException.KeyInvalidated("Keystore master key could not be recovered", e)
        } catch (e: SecureStorageException) {
            throw e
        } catch (e: Exception) {
            throw SecureStorageException.KeystoreUnavailable("Unable to access AndroidKeyStore key", e)
        }
    }

    override fun encrypt(plaintext: ByteArray, associatedData: ByteArray): ByteArray {
        val key = loadOrCreateKey()
        return try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, key)
            val iv = cipher.iv
            if (iv == null || iv.size != EXPECTED_IV_BYTES) {
                throw SecureStorageException.KeystoreUnavailable("Keystore produced unexpected GCM IV length")
            }
            if (associatedData.isNotEmpty()) {
                cipher.updateAAD(associatedData)
            }
            val ciphertext = cipher.doFinal(plaintext)
            ByteBuffer.allocate(HEADER_BYTES + iv.size + ciphertext.size)
                .put(PAYLOAD_VERSION)
                .put(iv.size.toByte())
                .put(iv)
                .put(ciphertext)
                .array()
        } catch (e: KeyPermanentlyInvalidatedException) {
            throw SecureStorageException.KeyInvalidated("Keystore master key invalidated during encrypt", e)
        } catch (e: SecureStorageException) {
            throw e
        } catch (e: Exception) {
            throw SecureStorageException.KeystoreUnavailable("Credential encryption failed", e)
        }
    }

    override fun decrypt(payload: ByteArray, associatedData: ByteArray): ByteArray {
        if (payload.size <= HEADER_BYTES + EXPECTED_IV_BYTES) {
            throw SecureStorageException.CorruptedCiphertext("Encrypted credential payload truncated")
        }
        val buffer = ByteBuffer.wrap(payload)
        val version = buffer.get()
        if (version != PAYLOAD_VERSION) {
            throw SecureStorageException.CorruptedCiphertext("Unsupported encrypted payload version: $version")
        }
        val ivLen = buffer.get().toInt() and 0xFF
        if (ivLen != EXPECTED_IV_BYTES || payload.size <= HEADER_BYTES + ivLen) {
            throw SecureStorageException.CorruptedCiphertext("Malformed encrypted payload IV header")
        }
        val iv = ByteArray(ivLen)
        buffer.get(iv)
        val ciphertext = ByteArray(buffer.remaining())
        buffer.get(ciphertext)

        val key = loadOrCreateKey()
        return try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
            if (associatedData.isNotEmpty()) {
                cipher.updateAAD(associatedData)
            }
            cipher.doFinal(ciphertext)
        } catch (e: KeyPermanentlyInvalidatedException) {
            throw SecureStorageException.KeyInvalidated("Keystore master key invalidated during decrypt", e)
        } catch (e: AEADBadTagException) {
            throw SecureStorageException.CorruptedCiphertext("Encrypted credential authentication tag mismatch", e)
        } catch (e: SecureStorageException) {
            throw e
        } catch (e: Exception) {
            throw SecureStorageException.CorruptedCiphertext("Credential decryption failed", e)
        }
    }

    override fun resetKey() {
        runCatching {
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            if (keyStore.containsAlias(keyAlias)) {
                keyStore.deleteEntry(keyAlias)
            }
        }
    }
}

/**
 * Pure JCA AES-256-GCM cipher strictly for `@VisibleForTesting` JVM unit-test constructors where
 * `AndroidKeyStore` is absent. Never injected by Hilt or instantiated in production builds.
 */
@androidx.annotation.VisibleForTesting
internal class JvmTestAesGcmCipher : AesGcmCipher {
    private val random = java.security.SecureRandom()
    private var secretKey: SecretKey = generateTestKey()

    private fun generateTestKey(): SecretKey =
        KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

    override fun encrypt(plaintext: ByteArray, associatedData: ByteArray): ByteArray {
        val iv = ByteArray(12).also { random.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, secretKey, GCMParameterSpec(128, iv))
        if (associatedData.isNotEmpty()) cipher.updateAAD(associatedData)
        val ct = cipher.doFinal(plaintext)
        return ByteBuffer.allocate(2 + iv.size + ct.size)
            .put(1.toByte())
            .put(iv.size.toByte())
            .put(iv)
            .put(ct)
            .array()
    }

    override fun decrypt(payload: ByteArray, associatedData: ByteArray): ByteArray {
        if (payload.size <= 14) throw SecureStorageException.CorruptedCiphertext("Truncated payload")
        val buffer = ByteBuffer.wrap(payload)
        if (buffer.get() != 1.toByte()) throw SecureStorageException.CorruptedCiphertext("Invalid version")
        val ivLen = buffer.get().toInt() and 0xFF
        val iv = ByteArray(ivLen).also { buffer.get(it) }
        val ct = ByteArray(buffer.remaining()).also { buffer.get(it) }
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(128, iv))
            if (associatedData.isNotEmpty()) cipher.updateAAD(associatedData)
            cipher.doFinal(ct)
        } catch (e: AEADBadTagException) {
            throw SecureStorageException.CorruptedCiphertext("Tag mismatch", e)
        } catch (e: Exception) {
            throw SecureStorageException.CorruptedCiphertext("Decrypt error", e)
        }
    }

    override fun resetKey() {
        secretKey = generateTestKey()
    }
}
