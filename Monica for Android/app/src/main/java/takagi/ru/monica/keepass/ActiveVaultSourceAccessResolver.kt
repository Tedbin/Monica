package takagi.ru.monica.keepass

import android.content.Context
import android.net.Uri
import java.io.File
import takagi.ru.monica.data.KeePassStorageLocation
import takagi.ru.monica.data.LocalKeePassDatabase
import takagi.ru.monica.data.resolvedActiveFilePath
import takagi.ru.monica.data.resolvedActiveStorageLocation
import takagi.ru.monica.utils.KeePassUriPermissionState
import takagi.ru.monica.utils.keePassUriPermissionState

enum class SourceAccessReason {
    USER_POLICY_READ_ONLY,
    PROVIDER_READ_ONLY,
    PERMISSION_MISSING,
    FILE_NOT_FOUND,
    FILE_NOT_WRITABLE,
    TEMPORARY_READ_ONLY,
}

data class VaultSourceAccess(
    val readable: Boolean,
    val writable: Boolean,
    val reason: SourceAccessReason? = null,
) {
    val effectiveReadOnly: Boolean get() = readable && !writable
}

internal object ActiveVaultSourceAccessResolver {
    fun resolve(
        context: Context,
        database: LocalKeePassDatabase,
        accessPolicy: KeePassDatabaseAccessPolicy = SharedPreferencesKeePassDatabaseAccessPolicy(context),
    ): VaultSourceAccess {
        val userReadOnly = accessPolicy.isReadOnly(database.id)
        val path = database.resolvedActiveFilePath()
        if (path.isBlank()) {
            return VaultSourceAccess(readable = false, writable = false, reason = SourceAccessReason.FILE_NOT_FOUND)
        }

        val location = database.resolvedActiveStorageLocation()
        if (location == KeePassStorageLocation.INTERNAL) {
            val root = runCatching { context.filesDir.canonicalFile }.getOrNull()
            val file = runCatching { File(context.filesDir, path).canonicalFile }.getOrNull()
            if (root == null || file == null || !file.path.startsWith(root.path + File.separator) || !file.exists()) {
                return VaultSourceAccess(readable = false, writable = false, reason = SourceAccessReason.FILE_NOT_FOUND)
            }
            if (!file.canRead()) {
                return VaultSourceAccess(readable = false, writable = false, reason = SourceAccessReason.FILE_NOT_FOUND)
            }
            if (userReadOnly) {
                return VaultSourceAccess(readable = true, writable = false, reason = SourceAccessReason.USER_POLICY_READ_ONLY)
            }
            val canWrite = file.canWrite()
            return if (canWrite) {
                VaultSourceAccess(readable = true, writable = true)
            } else {
                VaultSourceAccess(readable = true, writable = false, reason = SourceAccessReason.FILE_NOT_WRITABLE)
            }
        } else {
            // External URI
            val uri = runCatching { Uri.parse(path) }.getOrNull()
                ?: return VaultSourceAccess(readable = false, writable = false, reason = SourceAccessReason.FILE_NOT_FOUND)

            val permState = context.contentResolver.keePassUriPermissionState(uri)
            if (permState == KeePassUriPermissionState.MISSING) {
                val tempReadable = runCatching {
                    context.contentResolver.openInputStream(uri)?.use { true } ?: false
                }.getOrDefault(false)
                return if (tempReadable) {
                    if (userReadOnly) {
                        VaultSourceAccess(readable = true, writable = false, reason = SourceAccessReason.USER_POLICY_READ_ONLY)
                    } else {
                        VaultSourceAccess(readable = true, writable = false, reason = SourceAccessReason.TEMPORARY_READ_ONLY)
                    }
                } else {
                    VaultSourceAccess(readable = false, writable = false, reason = SourceAccessReason.PERMISSION_MISSING)
                }
            }

            if (userReadOnly) {
                return VaultSourceAccess(readable = true, writable = false, reason = SourceAccessReason.USER_POLICY_READ_ONLY)
            }

            return if (permState == KeePassUriPermissionState.READ_WRITE) {
                VaultSourceAccess(readable = true, writable = true)
            } else {
                VaultSourceAccess(readable = true, writable = false, reason = SourceAccessReason.PROVIDER_READ_ONLY)
            }
        }
    }
}
