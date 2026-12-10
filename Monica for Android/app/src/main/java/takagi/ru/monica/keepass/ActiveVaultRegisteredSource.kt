package takagi.ru.monica.keepass

import android.app.Application
import android.net.Uri
import android.os.ParcelFileDescriptor
import java.io.File
import takagi.ru.monica.data.KeePassStorageLocation
import takagi.ru.monica.data.LocalKeePassDatabase
import takagi.ru.monica.data.PasswordDatabase
import takagi.ru.monica.data.isRemoteSource
import takagi.ru.monica.data.resolvedActiveFilePath
import takagi.ru.monica.data.resolvedActiveStorageLocation
import takagi.ru.monica.utils.KeePassKeyFileStore

/**
 * A registered KeePass database that the owner process may unlock.
 *
 * Registration is not authorization: this object only proves that the row
 * refers to a readable local KDBX file. A session still requires explicit
 * credential material supplied to [ActiveVaultAccessAuthority.open].
 */
internal class ActiveVaultRegisteredDatabase(
    val row: LocalKeePassDatabase,
    val source: ActiveVaultSource,
) {
    val id: Long get() = row.id
    val name: String get() = row.name.ifBlank { row.filePath.substringAfterLast('/') }

    val usesKeyFile: Boolean
        get() = !row.keyFileUri.isNullOrBlank() || !row.keyFileInternalPath.isNullOrBlank()
}

internal object ActiveVaultRegisteredDatabases {
    fun resolve(application: Application, databaseId: Long): ActiveVaultRegisteredDatabase? {
        if (databaseId <= 0L) return null
        val row = runCatching {
            PasswordDatabase.getDatabase(application)
                .localKeePassDatabaseDao()
                .getAllDatabasesSync()
                .firstOrNull { it.id == databaseId }
        }.getOrNull() ?: return null
        return fromRow(application, row)
    }

    fun fromRow(
        application: Application,
        row: LocalKeePassDatabase,
    ): ActiveVaultRegisteredDatabase? {
        // Remote-only rows have no local source guarantee while remote sync is disabled.
        if (row.isRemoteSource()) return null
        val path = row.resolvedActiveFilePath().takeIf { it.isNotBlank() } ?: return null

        val sourceAccess = ActiveVaultSourceAccessResolver.resolve(application, row)
        if (!sourceAccess.readable) return null

        val source = if (row.resolvedActiveStorageLocation() == KeePassStorageLocation.INTERNAL) {
            internalSource(application, row, path, sourceAccess.effectiveReadOnly) ?: return null
        } else {
            externalSource(application, row, path, sourceAccess.effectiveReadOnly) ?: return null
        }
        return ActiveVaultRegisteredDatabase(row = row, source = source)
    }

    private fun internalSource(
        application: Application,
        row: LocalKeePassDatabase,
        path: String,
        readOnly: Boolean,
    ): ActiveVaultSource? {
        val root = runCatching { application.filesDir.canonicalFile }.getOrNull() ?: return null
        val file = runCatching { File(application.filesDir, path).canonicalFile }.getOrNull()
            ?: return null
        if (!file.path.startsWith(root.path + File.separator)) return null
        if (!file.isFile) return null
        return ActiveVaultSource(
            databaseId = row.id,
            sourceId = "registered:${row.id}",
            readOnly = readOnly,
            bytesReader = { runCatching { file.readBytes() }.getOrNull() },
            revisionProbe = {
                runCatching { KeePassSourceSafety.revisionOf(file).sha256 }.getOrNull()
            },
            revisionCacheKey = {
                "${file.length()}:${file.lastModified()}"
            },
        )
    }

    private fun externalSource(
        application: Application,
        row: LocalKeePassDatabase,
        path: String,
        readOnly: Boolean,
    ): ActiveVaultSource? {
        val uri = runCatching { Uri.parse(path) }.getOrNull() ?: return null
        if (uri.scheme != "content" && uri.scheme != "file") return null
        if (!canRead(application, uri)) return null
        return ActiveVaultSource(
            databaseId = row.id,
            sourceId = "registered:${row.id}",
            readOnly = readOnly,
            bytesReader = { readExternalBytes(application, uri) },
            revisionProbe = {
                readExternalBytes(application, uri)?.let { bytes ->
                    KeePassSourceSafety.revisionOf(bytes).sha256
                }
            },
            revisionCacheKey = { externalRevisionKey(application, uri) },
        )
    }

    private fun externalRevisionKey(application: Application, uri: Uri): String? =
        runCatching {
            if (uri.scheme == "file") {
                val file = uri.path?.let(::File) ?: return@runCatching null
                return@runCatching "${file.length()}:${file.lastModified()}"
            }
            // SAF providers do not expose a cheap, uniform last-modified
            // column. Size still invalidates the cache on append/truncate;
            // the short TTL bounds same-size external rewrites.
            val size = runCatching {
                application.contentResolver.openFileDescriptor(uri, "r")
                    ?.use { descriptor -> descriptor.statSize }
                    ?: -1L
            }.getOrDefault(-1L)
            size.toString()
        }.getOrNull()

    private fun canRead(application: Application, uri: Uri): Boolean = runCatching {
        val descriptor = application.contentResolver.openFileDescriptor(uri, "r")
        if (descriptor != null) {
            descriptor.close()
            true
        } else {
            application.contentResolver.openInputStream(uri)?.use { true } ?: false
        }
    }.getOrDefault(false)

    private fun readExternalBytes(application: Application, uri: Uri): ByteArray? =
        runCatching {
            val descriptorBytes = application.contentResolver.openFileDescriptor(uri, "r")
                ?.use { descriptor ->
                    ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { input ->
                        input.readBytes()
                    }
                }
            descriptorBytes ?: application.contentResolver.openInputStream(uri)?.use { it.readBytes() }
        }.getOrNull()
}

internal sealed interface ActiveVaultCredentialResult {
    data class Ready(val credential: ActiveVaultCredential) : ActiveVaultCredentialResult
    data class Unavailable(val failure: ActiveVaultFailure) : ActiveVaultCredentialResult
}

/**
 * Builds the one credential attempt for this unlock. There is intentionally no
 * fallback to a legacy session, a developer bypass or a plaintext-only row.
 */
internal object ActiveVaultRegisteredCredentials {
    fun forPassword(
        application: Application,
        database: ActiveVaultRegisteredDatabase,
        password: String,
    ): ActiveVaultCredentialResult {
        val keyFile = if (database.usesKeyFile) {
            keyFile(application, database) ?: return ActiveVaultCredentialResult.Unavailable(
                ActiveVaultFailure.CredentialSourceUnavailable
            )
        } else {
            null
        }
        return when {
            password.isNotEmpty() && keyFile != null ->
                ActiveVaultCredentialResult.Ready(
                    ActiveVaultCredential.PasswordAndKeyFile(password, keyFile)
                )
            password.isNotEmpty() ->
                ActiveVaultCredentialResult.Ready(ActiveVaultCredential.Password(password))
            keyFile != null ->
                ActiveVaultCredentialResult.Ready(ActiveVaultCredential.KeyFileOnly(keyFile))
            else ->
                ActiveVaultCredentialResult.Unavailable(ActiveVaultFailure.InvalidCredential)
        }
    }

    /**
     * Builds the credential for one autofill request check.
     *
     * The registered original key file is used when the database needs one, so
     * a key-file-only vault can be verified with no password while a combined
     * vault still requires the password. No stored database password or
     * internal key-file copy is consulted.
     */
    fun forRequestVerification(
        application: Application,
        database: ActiveVaultRegisteredDatabase,
        password: String,
    ): ActiveVaultCredentialResult {
        val keyFile = if (database.usesKeyFile) {
            keyFile(application, database) ?: return ActiveVaultCredentialResult.Unavailable(
                ActiveVaultFailure.CredentialSourceUnavailable
            )
        } else {
            null
        }
        return when {
            password.isNotEmpty() && keyFile != null ->
                ActiveVaultCredentialResult.Ready(
                    ActiveVaultCredential.PasswordAndKeyFile(password, keyFile)
                )
            password.isNotEmpty() ->
                ActiveVaultCredentialResult.Ready(ActiveVaultCredential.Password(password))
            keyFile != null ->
                ActiveVaultCredentialResult.Ready(ActiveVaultCredential.KeyFileOnly(keyFile))
            else ->
                ActiveVaultCredentialResult.Unavailable(ActiveVaultFailure.InvalidCredential)
        }
    }

    /** Null when the row has no key-file configuration, even if it uses none. */
    private fun keyFile(
        application: Application,
        database: ActiveVaultRegisteredDatabase,
    ): ActiveVaultKeyFile? {
        if (!database.usesKeyFile) return null
        val readers = ArrayList<ActiveVaultKeyFile>(2)
        database.row.keyFileUri?.takeIf { it.isNotBlank() }?.let { rawUri ->
            readers += ActiveVaultKeyFile {
                runCatching {
                    val uri = Uri.parse(rawUri)
                    val descriptorBytes = application.contentResolver
                        .openFileDescriptor(uri, "r")
                        ?.use { descriptor ->
                            ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { input ->
                                input.readBytes()
                            }
                        }
                    descriptorBytes
                        ?: application.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                }.getOrNull()
            }
        }
        database.row.keyFileInternalPath?.takeIf { it.isNotBlank() }?.let { path ->
            readers += ActiveVaultKeyFile {
                runCatching { KeePassKeyFileStore(application).readInternal(path) }.getOrNull()
            }
        }
        if (readers.isEmpty()) return null
        return ActiveVaultKeyFile {
            readers.firstNotNullOfOrNull { reader ->
                reader.readKeyFileBytes()?.takeIf { it.isNotEmpty() }
            }
        }
    }
}
