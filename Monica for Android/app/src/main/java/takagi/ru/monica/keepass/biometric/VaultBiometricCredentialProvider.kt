package takagi.ru.monica.keepass.biometric

import android.content.Context
import android.security.keystore.KeyPermanentlyInvalidatedException
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import java.nio.charset.StandardCharsets

/**
 * High-level provider for KDBX biometric credential binding and recovery.
 *
 * It bridges the AndroidX [BiometricPrompt.CryptoObject] with [VaultBiometricEnrollmentStore]
 * and [VaultBiometricKeyManager]. Real KDBX file decoding remains strictly mandatory
 * upon credential recovery.
 */
internal object VaultBiometricCredentialProvider {
    fun canAuthenticate(context: Context): Boolean {
        val manager = BiometricManager.from(context.applicationContext)
        return manager.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG) ==
            BiometricManager.BIOMETRIC_SUCCESS
    }

    fun isEnrolled(context: Context, databaseId: Long): Boolean = runCatching {
        val store = VaultBiometricEnrollmentStore(context)
        if (!store.isEnrolled(databaseId)) return@runCatching false
        val enrollment = store.getEnrollment(databaseId) ?: return@runCatching false
        VaultBiometricKeyManager.getKey(enrollment.keyAlias) != null
    }.getOrDefault(false)

    fun prepareEnrollmentCryptoObject(
        context: Context,
        databaseId: Long,
        alias: String = VaultBiometricEnrollmentStore.defaultAlias(databaseId),
    ): Result<BiometricPrompt.CryptoObject> = runCatching {
        // Clean any old pending key before re-enrolling
        VaultBiometricKeyManager.deleteKey(alias)
        val cipher = VaultBiometricKeyManager.createEncryptCipher(alias)
        BiometricPrompt.CryptoObject(cipher)
    }

    fun completeEnrollment(
        context: Context,
        databaseId: Long,
        cryptoObject: BiometricPrompt.CryptoObject,
        password: String,
        sourceId: String = "",
        keyAlias: String = VaultBiometricEnrollmentStore.defaultAlias(databaseId),
    ): Result<Unit> = runCatching {
        val cipher = cryptoObject.cipher
            ?: throw IllegalStateException("CryptoObject contains no cipher")
        val ciphertext = cipher.doFinal(password.toByteArray(StandardCharsets.UTF_8))
        val iv = cipher.iv ?: throw IllegalStateException("Cipher produced null IV")
        val store = VaultBiometricEnrollmentStore(context)
        val oldEnrollment = store.getEnrollment(databaseId)
        store.saveEnrollment(
            databaseId = databaseId,
            keyAlias = keyAlias,
            iv = iv,
            ciphertext = ciphertext,
            sourceId = sourceId,
        )
        // Clean up previous key alias if different from new key alias
        if (oldEnrollment != null && oldEnrollment.keyAlias != keyAlias) {
            VaultBiometricKeyManager.deleteKey(oldEnrollment.keyAlias)
        }
    }

    fun cleanupPendingKey(alias: String) {
        VaultBiometricKeyManager.deleteKey(alias)
    }

    fun prepareUnlockCryptoObject(
        context: Context,
        databaseId: Long,
    ): Result<BiometricPrompt.CryptoObject> = runCatching {
        val store = VaultBiometricEnrollmentStore(context)
        val enrollment = store.getEnrollment(databaseId)
            ?: throw IllegalStateException("No enrollment found for databaseId: $databaseId")
        try {
            val cipher = VaultBiometricKeyManager.createDecryptCipher(
                alias = enrollment.keyAlias,
                iv = enrollment.iv,
            )
            BiometricPrompt.CryptoObject(cipher)
        } catch (invalidated: KeyPermanentlyInvalidatedException) {
            // New biometrics added or biometric hardware state changed: fail closed and clear enrollment
            revokeEnrollment(context, databaseId)
            throw invalidated
        }
    }

    fun completeUnlock(
        context: Context,
        databaseId: Long,
        cryptoObject: BiometricPrompt.CryptoObject,
        expectedSourceId: String? = null,
    ): Result<String> = runCatching {
        val store = VaultBiometricEnrollmentStore(context)
        val enrollment = store.getEnrollment(databaseId)
            ?: throw IllegalStateException("No enrollment found for databaseId: $databaseId")
        if (expectedSourceId != null && enrollment.sourceId.isNotEmpty() && enrollment.sourceId != expectedSourceId) {
            revokeEnrollment(context, databaseId)
            throw VaultBiometricSourceMismatchException()
        }
        val cipher = cryptoObject.cipher
            ?: throw IllegalStateException("CryptoObject contains no cipher")
        val plaintextBytes = cipher.doFinal(enrollment.ciphertext)
        String(plaintextBytes, StandardCharsets.UTF_8)
    }

    fun revokeEnrollment(context: Context, databaseId: Long) {
        val store = VaultBiometricEnrollmentStore(context)
        val enrollment = store.getEnrollment(databaseId)
        val alias = enrollment?.keyAlias ?: VaultBiometricEnrollmentStore.defaultAlias(databaseId)
        VaultBiometricKeyManager.deleteKey(alias)
        store.clearEnrollment(databaseId)
    }
}

internal class VaultBiometricSourceMismatchException :
    IllegalStateException("Biometric enrollment source mismatch")
