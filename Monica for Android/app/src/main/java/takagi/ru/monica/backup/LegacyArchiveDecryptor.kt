package takagi.ru.monica.backup

import javax.crypto.AEADBadTagException
import javax.crypto.BadPaddingException
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import javax.crypto.SecretKeyFactory

fun interface LegacyArchiveDecryptor {
    fun decrypt(
        encryptedArchive: ByteArray,
        credentials: RestoreCredentialMaterial,
    ): LegacyDecryptionResult
}

sealed interface LegacyDecryptionResult {
    data class Decrypted(val archiveBytes: ByteArray) : LegacyDecryptionResult

    data object PasswordRequired : LegacyDecryptionResult

    data object WrongCredentials : LegacyDecryptionResult

    data object Unsupported : LegacyDecryptionResult

    data class Failed(val safeDetail: String? = null) : LegacyDecryptionResult
}

/**
 * Decrypts the legacy Monica `.enc.zip` container in memory using the explicit
 * restore password. The decrypted ZIP is never written to disk by this class.
 *
 * Format: `MONICA_ENC_V1` | salt(32) | iv(12) | AES-256-GCM ciphertext
 * KDF: PBKDF2WithHmacSHA256, 100000 iterations, 256-bit key.
 */
class MonicaLegacyBackupDecryptor : LegacyArchiveDecryptor {
    override fun decrypt(
        encryptedArchive: ByteArray,
        credentials: RestoreCredentialMaterial,
    ): LegacyDecryptionResult {
        if (!credentials.hasPassword) return LegacyDecryptionResult.PasswordRequired

        val magic = FILE_MAGIC.toByteArray(Charsets.UTF_8)
        if (encryptedArchive.size < magic.size + SALT_LENGTH + GCM_IV_LENGTH) {
            return LegacyDecryptionResult.Unsupported
        }
        for (index in magic.indices) {
            if (encryptedArchive[index] != magic[index]) {
                return LegacyDecryptionResult.Unsupported
            }
        }

        val salt = encryptedArchive.copyOfRange(magic.size, magic.size + SALT_LENGTH)
        val iv = encryptedArchive.copyOfRange(
            magic.size + SALT_LENGTH,
            magic.size + SALT_LENGTH + GCM_IV_LENGTH,
        )
        val ciphertext = encryptedArchive.copyOfRange(
            magic.size + SALT_LENGTH + GCM_IV_LENGTH,
            encryptedArchive.size,
        )

        var password: CharArray? = null
        var keyBytes: ByteArray? = null
        var spec: PBEKeySpec? = null
        try {
            password = credentials.passwordCopy() ?: return LegacyDecryptionResult.PasswordRequired
            spec = PBEKeySpec(password, salt, PBKDF2_ITERATIONS, KEY_SIZE_BITS)
            keyBytes = SecretKeyFactory.getInstance(PBKDF2_ALGORITHM)
                .generateSecret(spec)
                .encoded
            val key = SecretKeySpec(keyBytes, "AES")
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv))
            return LegacyDecryptionResult.Decrypted(cipher.doFinal(ciphertext))
        } catch (_: AEADBadTagException) {
            return LegacyDecryptionResult.WrongCredentials
        } catch (_: BadPaddingException) {
            return LegacyDecryptionResult.WrongCredentials
        } catch (_: Exception) {
            return LegacyDecryptionResult.Failed()
        } finally {
            spec?.clearPassword()
            password?.fill('\u0000')
            keyBytes?.fill(0)
            salt.fill(0)
            iv.fill(0)
        }
    }

    private companion object {
        const val FILE_MAGIC = "MONICA_ENC_V1"
        const val ALGORITHM = "AES"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val PBKDF2_ALGORITHM = "PBKDF2WithHmacSHA256"
        const val PBKDF2_ITERATIONS = 100000
        const val KEY_SIZE_BITS = 256
        const val SALT_LENGTH = 32
        const val GCM_TAG_LENGTH_BITS = 128
        const val GCM_IV_LENGTH = 12
    }
}
