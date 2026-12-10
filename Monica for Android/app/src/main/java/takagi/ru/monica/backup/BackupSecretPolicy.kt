package takagi.ru.monica.backup

import java.net.URI

internal class BackupSecretMaterialException : Exception("Secret material is not allowed in a manual backup")

internal class InvalidBackupKeyFileHintException : Exception("Invalid key file hint")

/**
 * Fail-closed allowlist for the non-secret settings that may accompany a KDBX
 * snapshot. Unknown non-secret keys are dropped so new app settings do not
 * break backups; any secret-looking key or value aborts the backup.
 */
object BackupSettingsPolicy {
    const val MAX_SETTINGS_BYTES: Int = 64 * 1024
    const val MAX_VALUE_LENGTH: Int = 512

    private val allowedKeys: Set<String> = setOf(
        "app.locale",
        "app.language",
        "app.theme_mode",
        "app.dark_mode",
        "app.dynamic_color",
        "app.auto_lock_minutes",
        "app.auto_lock_timeout_seconds",
        "app.clipboard_clear_seconds",
        "app.hide_passwords",
        "app.show_password_strength",
        "app.font_scale",
        "app.start_screen",
        "app.default_landing",
        "app.keepass.default_group",
        "app.keepass.read_only",
        "app.autofill.enabled",
        "app.autofill.save_prompt_enabled",
        "app.notifications.enabled",
        "app.screenshot_protection_enabled",
        "app.list_sort_order",
        "app.list_layout",
        "app.card_wallet_view_mode",
        "app.quick_copy_enabled",
        "app.backup.include_images",
    )

    private val forbiddenKeyFragments = listOf(
        "password",
        "passwd",
        "secret",
        "token",
        "credential",
        "privatekey",
        "masterkey",
        "apikey",
        "keyfile",
        "session",
        "cookie",
        "authorization",
        "dek",
        "mdk",
    )

    private val hexBlob = Regex("[0-9a-fA-F]{64,}")
    private val base64Blob = Regex("[A-Za-z0-9+/]{128,}={0,2}")
    private val jwtLike = Regex("[A-Za-z0-9_-]{16,}\\.[A-Za-z0-9_-]{16,}\\.[A-Za-z0-9_-]{16,}")

    /**
     * @throws BackupSecretMaterialException when a secret-looking key or value
     * is present. The archive writer is never started in that case.
     */
    fun sanitize(settings: Map<String, String>): Map<String, String> {
        val sanitized = LinkedHashMap<String, String>()
        var totalBytes = 0
        for ((rawKey, rawValue) in settings) {
            val key = rawKey.trim()
            require(key.isNotEmpty()) { "Empty settings key" }
            if (key in allowedKeys) {
                if (rawValue.length > MAX_VALUE_LENGTH || containsSecretLikeValue(rawValue)) {
                    throw BackupSecretMaterialException()
                }
                totalBytes += key.length + rawValue.length
                if (totalBytes > MAX_SETTINGS_BYTES) throw BackupSecretMaterialException()
                sanitized[key] = rawValue
                continue
            }
            // Unknown secret-looking keys abort the backup; unknown benign keys
            // are dropped so future app settings cannot silently enter a backup.
            if (containsForbiddenKeyMaterial(key)) throw BackupSecretMaterialException()
        }
        return sanitized
    }

    fun isAllowedKey(key: String): Boolean = key in allowedKeys

    fun containsForbiddenKeyMaterial(key: String): Boolean {
        val normalized = key.lowercase().filter { it.isLetterOrDigit() }
        return forbiddenKeyFragments.any(normalized::contains)
    }

    private fun containsSecretLikeValue(value: String): Boolean {
        if (value.any { it == '\n' || it == '\r' || it == '\u0000' }) return true
        val trimmed = value.trim()
        if (trimmed.isEmpty()) return false
        if (trimmed.any { it == '{' || it == '}' || it == '[' || it == ']' || it == '"' }) return true
        if (trimmed.startsWith("-----BEGIN", ignoreCase = true)) return true
        if (trimmed.contains("PRIVATE KEY-----", ignoreCase = true)) return true
        if (hexBlob.containsMatchIn(trimmed)) return true
        if (base64Blob.containsMatchIn(trimmed)) return true
        if (jwtLike.containsMatchIn(trimmed)) return true
        return false
    }
}

/**
 * Key file hints may only carry a name and a clean URI. Query strings,
 * fragments and user info are rejected because they can smuggle credentials.
 */
object BackupKeyFileHintPolicy {
    const val MAX_NAME_LENGTH: Int = 256
    const val MAX_URI_LENGTH: Int = 2048

    private val allowedSchemes = setOf("content", "file")

    fun sanitize(hint: BackupKeyFileHint?): BackupKeyFileHint? {
        if (hint == null) return null
        if (!hint.required) {
            if (!hint.displayName.isNullOrBlank() || !hint.uriHint.isNullOrBlank()) {
                throw InvalidBackupKeyFileHintException()
            }
            return null
        }
        val displayName = hint.displayName
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.also {
                if (it.length > MAX_NAME_LENGTH || it.any(Char::isISOControl)) {
                    throw InvalidBackupKeyFileHintException()
                }
            }
        val uriHint = hint.uriHint
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.also { raw ->
                if (raw.length > MAX_URI_LENGTH || raw.any(Char::isISOControl)) {
                    throw InvalidBackupKeyFileHintException()
                }
                val uri = try {
                    URI(raw)
                } catch (_: Exception) {
                    throw InvalidBackupKeyFileHintException()
                }
                if (uri.userInfo != null || uri.rawQuery != null || uri.rawFragment != null) {
                    throw InvalidBackupKeyFileHintException()
                }
                if (uri.scheme?.lowercase() !in allowedSchemes) {
                    throw InvalidBackupKeyFileHintException()
                }
            }
        return BackupKeyFileHint(required = true, displayName = displayName, uriHint = uriHint)
    }
}

object KdbxSnapshotPolicy {
    const val HEADER_SIZE: Int = 8
    const val MAX_SNAPSHOT_BYTES: Long = 512L * 1024L * 1024L

    // KDBX signature: 0x9AA2D903 0xB54BFB67, stored little-endian.
    private val signature = byteArrayOf(
        0x03,
        0xD9.toByte(),
        0xA2.toByte(),
        0x9A.toByte(),
        0x67,
        0xFB.toByte(),
        0x4B,
        0xB5.toByte(),
    )

    fun isKdbxHeader(header: ByteArray): Boolean {
        if (header.size < HEADER_SIZE) return false
        for (index in signature.indices) {
            if (header[index] != signature[index]) return false
        }
        return true
    }
}
