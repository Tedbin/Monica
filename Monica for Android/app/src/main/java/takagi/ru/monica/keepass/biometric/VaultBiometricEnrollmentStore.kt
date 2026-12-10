package takagi.ru.monica.keepass.biometric

import android.content.Context
import android.util.Base64
import java.security.KeyStore

internal data class VaultBiometricEnrollment(
    val databaseId: Long,
    val sourceId: String = "",
    val keyAlias: String,
    val iv: ByteArray,
    val ciphertext: ByteArray,
    val enrolledAtMillis: Long,
    val version: Int = VaultBiometricEnrollmentStore.VERSION_CURRENT,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is VaultBiometricEnrollment) return false
        return databaseId == other.databaseId &&
            sourceId == other.sourceId &&
            keyAlias == other.keyAlias &&
            iv.contentEquals(other.iv) &&
            ciphertext.contentEquals(other.ciphertext) &&
            enrolledAtMillis == other.enrolledAtMillis &&
            version == other.version
    }

    override fun hashCode(): Int {
        var result = databaseId.hashCode()
        result = 31 * result + sourceId.hashCode()
        result = 31 * result + keyAlias.hashCode()
        result = 31 * result + iv.contentHashCode()
        result = 31 * result + ciphertext.contentHashCode()
        result = 31 * result + enrolledAtMillis.hashCode()
        result = 31 * result + version.hashCode()
        return result
    }
}

/**
 * Isolated persistence for KDBX database biometric enrollments.
 *
 * It stores only the hardware-authenticated AEAD ciphertext, initialization
 * vector, key alias, and registered source identity binding. Plaintext database
 * passwords are never stored. This storage is excluded from normal exports and backups.
 */
internal class VaultBiometricEnrollmentStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(
        PREFS_NAME,
        Context.MODE_PRIVATE,
    )

    fun isEnrolled(databaseId: Long): Boolean =
        prefs.contains(keyCiphertext(databaseId))

    fun getEnrollment(databaseId: Long): VaultBiometricEnrollment? {
        val ciphertextB64 = prefs.getString(keyCiphertext(databaseId), null) ?: return null
        val ivB64 = prefs.getString(keyIv(databaseId), null) ?: return null
        val alias = prefs.getString(keyAlias(databaseId), null) ?: defaultAlias(databaseId)
        val sourceId = prefs.getString(keySourceId(databaseId), "") ?: ""
        val version = prefs.getInt(keyVersion(databaseId), VERSION_LEGACY)
        val enrolledAt = prefs.getLong(keyEnrolledAt(databaseId), 0L)
        return try {
            VaultBiometricEnrollment(
                databaseId = databaseId,
                sourceId = sourceId,
                keyAlias = alias,
                iv = Base64.decode(ivB64, Base64.NO_WRAP),
                ciphertext = Base64.decode(ciphertextB64, Base64.NO_WRAP),
                enrolledAtMillis = enrolledAt,
                version = version,
            )
        } catch (e: Exception) {
            clearEnrollment(databaseId)
            null
        }
    }

    fun saveEnrollment(
        databaseId: Long,
        keyAlias: String,
        iv: ByteArray,
        ciphertext: ByteArray,
        sourceId: String = "",
        version: Int = VERSION_CURRENT,
    ) {
        prefs.edit()
            .putString(keyCiphertext(databaseId), Base64.encodeToString(ciphertext, Base64.NO_WRAP))
            .putString(keyIv(databaseId), Base64.encodeToString(iv, Base64.NO_WRAP))
            .putString(keyAlias(databaseId), keyAlias)
            .putString(keySourceId(databaseId), sourceId)
            .putInt(keyVersion(databaseId), version)
            .putLong(keyEnrolledAt(databaseId), System.currentTimeMillis())
            .apply()
    }

    fun clearEnrollment(databaseId: Long) {
        prefs.edit()
            .remove(keyCiphertext(databaseId))
            .remove(keyIv(databaseId))
            .remove(keyAlias(databaseId))
            .remove(keySourceId(databaseId))
            .remove(keyVersion(databaseId))
            .remove(keyEnrolledAt(databaseId))
            .apply()
    }

    fun clearAll() {
        prefs.edit().clear().apply()
    }

    /**
     * A process death between pending-key creation and enrollment leaves the
     * hardware key behind. Drop any pending key for this database that is not
     * the one owned by the current request.
     */
    fun cleanupPendingAliases(databaseId: Long, keepAlias: String? = null) {
        val prefix = pendingAliasPrefix(databaseId)
        runCatching {
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            keyStore.aliases().toList()
                .filter { it.startsWith(prefix) && it != keepAlias }
                .forEach { alias -> runCatching { keyStore.deleteEntry(alias) } }
        }
    }

    companion object {
        const val VERSION_LEGACY = 1
        const val VERSION_CURRENT = 2

        private const val PREFS_NAME = "monica_vault_biometric_enrollment"
        private const val PREFIX_CIPHERTEXT = "ciphertext_"
        private const val PREFIX_IV = "iv_"
        private const val PREFIX_ALIAS = "alias_"
        private const val PREFIX_SOURCE_ID = "source_id_"
        private const val PREFIX_VERSION = "version_"
        private const val PREFIX_ENROLLED_AT = "enrolled_at_"

        fun defaultAlias(databaseId: Long): String = "monica_vault_bio_key_$databaseId"

        fun pendingAlias(databaseId: Long, requestId: String): String =
            "${pendingAliasPrefix(databaseId)}${requestId.take(8)}"

        private fun pendingAliasPrefix(databaseId: Long): String =
            "monica_vault_bio_pending_${databaseId}_"

        private const val ANDROID_KEYSTORE = "AndroidKeyStore"

        private fun keyCiphertext(databaseId: Long) = "$PREFIX_CIPHERTEXT$databaseId"
        private fun keyIv(databaseId: Long) = "$PREFIX_IV$databaseId"
        private fun keyAlias(databaseId: Long) = "$PREFIX_ALIAS$databaseId"
        private fun keySourceId(databaseId: Long) = "$PREFIX_SOURCE_ID$databaseId"
        private fun keyVersion(databaseId: Long) = "$PREFIX_VERSION$databaseId"
        private fun keyEnrolledAt(databaseId: Long) = "$PREFIX_ENROLLED_AT$databaseId"
    }
}
