package takagi.ru.monica.keepass

import android.app.Application
import androidx.annotation.VisibleForTesting
import app.keemobile.kotpass.cryptography.EncryptedValue
import app.keemobile.kotpass.database.Credentials
import app.keemobile.kotpass.database.KeePassDatabase
import app.keemobile.kotpass.database.decode
import app.keemobile.kotpass.errors.CryptoError
import app.keemobile.kotpass.errors.FormatError
import app.keemobile.kotpass.errors.KeyfileError
import java.io.ByteArrayInputStream
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import takagi.ru.monica.backup.BackupKeyFileHint
import takagi.ru.monica.backup.availableCategories
import takagi.ru.monica.backup.KdbxCredentialVerifier
import takagi.ru.monica.backup.KdbxVerificationResult
import takagi.ru.monica.backup.PlaintextExportControl
import takagi.ru.monica.backup.PlaintextExportControlState
import takagi.ru.monica.backup.PlaintextExportEntry
import takagi.ru.monica.backup.PlaintextExportSource
import takagi.ru.monica.backup.PlaintextExportSourceSnapshot
import takagi.ru.monica.backup.ReadOnlyKdbxSnapshot
import takagi.ru.monica.backup.RestoreCommitFailure
import takagi.ru.monica.backup.RestoreCommitResult
import takagi.ru.monica.backup.RestoreCredentialMaterial
import takagi.ru.monica.backup.ActiveVaultRestoreTarget
import takagi.ru.monica.data.KeePassStorageLocation
import takagi.ru.monica.data.LocalKeePassDatabase
import takagi.ru.monica.data.resolvedActiveFilePath
import takagi.ru.monica.data.resolvedActiveStorageLocation
import takagi.ru.monica.utils.KeePassCodecSupport

/**
 * Production adapters for KDX-15 manual backup, explicit-credential restore and
 * plaintext export.
 *
 * Reads happen only through a live [ActiveVaultRuntime] session and a scoped
 * BACKUP_EXPORT lease. There is no Room projection, legacy database or cache
 * fallback, and no write path is opened by a read.
 */
internal object ActiveVaultBackupBridge {
    data class ActiveVaultDescription(
        val databaseId: Long,
        val displayName: String,
        val entryCount: Int,
        val usesKeyFile: Boolean,
        val keyFileName: String?,
        val readOnly: Boolean,
    )

    data class ExportSessionSummary(
        val description: ActiveVaultDescription,
        val categories: List<String>,
        val sourceRevision: String,
    )

    fun describeActiveVault(): ActiveVaultDescription? {
        val session = ActiveVaultRuntime.currentSessionSnapshot() ?: return null
        val registered = ActiveVaultRuntime.registeredDatabase(session.databaseId) ?: return null
        val entryCount = activeEntryCount() ?: return null
        return ActiveVaultDescription(
            databaseId = registered.id,
            displayName = registered.name,
            entryCount = entryCount,
            usesKeyFile = registered.usesKeyFile,
            keyFileName = registered.row.keyFileName
                ?: registered.row.keyFileUri?.substringAfterLast('/')?.takeIf { it.isNotBlank() },
            readOnly = session.readOnly,
        )
    }

    fun describeForExport(): ExportSessionSummary? {
        val session = ActiveVaultRuntime.currentSessionSnapshot() ?: return null
        val registered = ActiveVaultRuntime.registeredDatabase(session.databaseId) ?: return null
        val source = openPlaintextExportSession() ?: return null
        return try {
            val snapshot = source.readEntries()
            ExportSessionSummary(
                description = ActiveVaultDescription(
                    databaseId = registered.id,
                    displayName = registered.name,
                    entryCount = snapshot.entries.size,
                    usesKeyFile = registered.usesKeyFile,
                    keyFileName = registered.row.keyFileName
                        ?: registered.row.keyFileUri?.substringAfterLast('/')
                            ?.takeIf { it.isNotBlank() },
                    readOnly = session.readOnly,
                ),
                categories = snapshot.entries.availableCategories(),
                sourceRevision = snapshot.sourceRevision,
            )
        } catch (_: Exception) {
            null
        } finally {
            source.close()
        }
    }

    @VisibleForTesting
    internal fun activeEntryCount(): Int? {
        val source = openPlaintextExportSession() ?: return null
        return try {
            source.readEntries().entries.size
        } catch (_: Exception) {
            null
        } finally {
            source.close()
        }
    }

    fun openPlaintextExportSession(): ActiveVaultPlaintextExportSession? {
        val session = ActiveVaultRuntime.currentSessionSnapshot() ?: return null
        return when (val lease = ActiveVaultRuntime.requestBackupExportLease()) {
            is ActiveVaultLeaseResult.Granted ->
                ActiveVaultPlaintextExportSession(
                    lease = lease.lease,
                    sourceRevision = session.sourceRevision,
                )
            is ActiveVaultLeaseResult.Failed -> null
        }
    }

    fun openBackupSnapshot(databaseId: Long): ReadOnlyKdbxSnapshot? {
        val session = ActiveVaultRuntime.currentSessionSnapshot() ?: return null
        if (session.databaseId != databaseId) return null
        val registered = ActiveVaultRuntime.registeredDatabase(databaseId) ?: return null
        val lease = when (val result = ActiveVaultRuntime.requestBackupExportLease()) {
            is ActiveVaultLeaseResult.Granted -> result.lease
            is ActiveVaultLeaseResult.Failed -> return null
        }
        return try {
            val bytes = registered.source.readBytes() ?: return null
            val revision = KeePassSourceSafety.revisionOf(bytes).sha256
            if (revision != session.sourceRevision) {
                bytes.fill(0)
                return null
            }
            val entries = when (val listed = ActiveVaultRuntime.list(lease)) {
                is ActiveVaultReadResult.Success -> listed.value
                is ActiveVaultReadResult.Failure -> {
                    bytes.fill(0)
                    return null
                }
            }
            WipingReadOnlySnapshot(
                displayName = registered.name,
                entryCount = entries.size,
                keyFileHint = keyFileHint(registered),
                bytes = bytes,
            )
        } catch (_: Exception) {
            null
        } finally {
            ActiveVaultRuntime.completeLease(lease)
        }
    }

    /**
     * Re-authenticates the current user against the live KDBX with an explicitly
     * re-entered master password. The live session credential is not consulted.
     */
    fun verifyMasterPassword(
        password: String,
        vault: VaultKdbxAccess = ActiveVaultRuntime,
    ): Boolean {
        val session = vault.currentSessionSnapshot() ?: return false
        val registered = vault.registeredDatabase(session.databaseId) ?: return false
        if (password.isEmpty() && !registered.usesKeyFile) return false
        val credential = when (
            val built = vault.kdbxAccess()?.credentialForPassword(registered, password)
                ?: return false
        ) {
            is ActiveVaultCredentialResult.Ready -> built.credential
            is ActiveVaultCredentialResult.Unavailable -> return false
        }
        val bytes = try {
            registered.source.readBytes() ?: return false
        } catch (_: Exception) {
            return false
        } catch (_: OutOfMemoryError) {
            // A very large vault cannot be re-decoded for this one-shot proof.
            // Fail closed instead of killing the process; the export never starts.
            return false
        }
        val material = credential.toRestoreMaterial() ?: run {
            bytes.fill(0)
            return false
        }
        return try {
            KotpassKdbxCredentialVerifier().verify(bytes, material) is KdbxVerificationResult.Verified
        } catch (_: OutOfMemoryError) {
            false
        } finally {
            material.close()
            bytes.fill(0)
        }
    }

    private fun keyFileHint(database: ActiveVaultRegisteredDatabase): BackupKeyFileHint? {
        if (!database.usesKeyFile) return null
        val name = database.row.keyFileName
            ?: database.row.keyFileUri?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
        return BackupKeyFileHint(required = true, displayName = name)
    }

    private fun ActiveVaultCredential.toRestoreMaterial(): RestoreCredentialMaterial? =
        when (this) {
            is ActiveVaultCredential.Password ->
                RestoreCredentialMaterial.fromPassword(password)
            is ActiveVaultCredential.KeyFileOnly -> {
                val bytes = keyFile.readKeyFileBytes() ?: return null
                try {
                    RestoreCredentialMaterial.fromKeyFile(bytes)
                } finally {
                    bytes.fill(0)
                }
            }
            is ActiveVaultCredential.PasswordAndKeyFile -> {
                val bytes = keyFile.readKeyFileBytes() ?: return null
                try {
                    RestoreCredentialMaterial.fromPasswordAndKeyFile(password, bytes)
                } finally {
                    bytes.fill(0)
                }
            }
            ActiveVaultCredential.Cancelled -> null
        }
}

/**
 * One BACKUP_EXPORT lease bound read/abort view. The lease is released by
 * [close]; the KDBX source is never written.
 */
internal class ActiveVaultPlaintextExportSession(
    private val lease: ActiveVaultLease,
    private val sourceRevision: String,
) : PlaintextExportSource, PlaintextExportControl, Closeable {
    private var ended: Boolean = false

    override fun readEntries(): PlaintextExportSourceSnapshot {
        val entries = when (val listed = ActiveVaultRuntime.list(lease)) {
            is ActiveVaultReadResult.Success -> listed.value
            is ActiveVaultReadResult.Failure ->
                throw IllegalStateException("Active vault is not readable (${listed.failure})")
        }
        return PlaintextExportSourceSnapshot(
            sourceRevision = sourceRevision,
            entries = entries.map { entry ->
                PlaintextExportEntry(
                    uuid = entry.uuid,
                    title = entry.title,
                    username = entry.userName,
                    password = entry.password,
                    url = entry.url,
                    notes = entry.notes,
                    customFields = entry.customFields,
                    groupPath = entry.groupPath,
                )
            },
        )
    }

    override fun state(): PlaintextExportControlState {
        if (ended || !ActiveVaultRuntime.hasActiveSession()) {
            return PlaintextExportControlState.LOCKED
        }
        // KDX-15-B requires the revision/lock lease check before every row so
        // a vault switch or external source change stops the export at once.
        return when (ActiveVaultRuntime.leaseStatus(lease)) {
            is ActiveVaultReadResult.Success -> PlaintextExportControlState.CONTINUE
            is ActiveVaultReadResult.Failure -> PlaintextExportControlState.LOCKED
        }
    }

    override fun close() {
        if (ended) return
        ended = true
        ActiveVaultRuntime.completeLease(lease)
    }
}

private class WipingReadOnlySnapshot(
    override val displayName: String,
    override val entryCount: Int,
    override val keyFileHint: BackupKeyFileHint?,
    private val bytes: ByteArray,
) : ReadOnlyKdbxSnapshot {
    private var closed = false

    override val encryptedStream: InputStream = object : ByteArrayInputStream(bytes) {
        override fun close() {
            bytes.fill(0)
        }
    }

    override fun close() {
        if (!closed) {
            closed = true
            bytes.fill(0)
        }
    }
}

/**
 * Re-opens the supplied encrypted snapshot with exactly the explicit
 * credentials. It never consults the active session, a stored password or a
 * remembered key file.
 */
internal class KotpassKdbxCredentialVerifier : KdbxCredentialVerifier {
    override fun verify(
        encryptedSnapshot: ByteArray,
        credentials: RestoreCredentialMaterial,
    ): KdbxVerificationResult {
        if (!credentials.hasAnyMaterial) return KdbxVerificationResult.WrongCredentials
        val password = credentials.passwordCopy()
        val keyFile = credentials.keyFileBytesCopy()
        try {
            val credential = when {
                password != null && keyFile != null -> Credentials.from(
                    EncryptedValue.fromString(password.concatToString()),
                    keyFile.copyOf(),
                )
                password != null -> Credentials.from(
                    EncryptedValue.fromString(password.concatToString()),
                )
                keyFile != null -> Credentials.from(keyFile.copyOf())
                else -> return KdbxVerificationResult.WrongCredentials
            }
            val database = KeePassDatabase.decode(
                ByteArrayInputStream(encryptedSnapshot),
                credential,
                contentParser = KeePassCodecSupport.contentParser,
                cipherProviders = KeePassCodecSupport.cipherProviders,
            )
            return KdbxVerificationResult.Verified(countEntries(database.content.group))
        } catch (_: CryptoError.InvalidKey) {
            return KdbxVerificationResult.WrongCredentials
        } catch (_: KeyfileError) {
            return KdbxVerificationResult.WrongCredentials
        } catch (_: FormatError) {
            return KdbxVerificationResult.CorruptOrUnsupported
        } catch (_: CryptoError) {
            return KdbxVerificationResult.CorruptOrUnsupported
        } catch (_: IOException) {
            return KdbxVerificationResult.CorruptOrUnsupported
        } catch (_: IllegalArgumentException) {
            return KdbxVerificationResult.CorruptOrUnsupported
        } catch (_: OutOfMemoryError) {
            // The caller reports a typed verification failure; it must never be
            // mistaken for valid credentials or crash the process.
            return KdbxVerificationResult.Unavailable("out-of-memory")
        } finally {
            password?.fill('\u0000')
            keyFile?.fill(0)
        }
    }

    private fun countEntries(group: app.keemobile.kotpass.models.Group): Int =
        group.entries.size + group.groups.sumOf(::countEntries)
}

/**
 * Production restore target for one registered database.
 *
 * It re-verifies the explicit credentials, refuses read-only sources and the
 * user's read-only database flag, atomically replaces the internal KDBX file,
 * and re-opens it with the same explicit credentials. Any failure rolls the
 * original bytes back and the existing database stays unchanged.
 */
internal class ActiveVaultFileRestoreTarget(
    private val application: Application,
    private val databaseId: Long,
    private val verifier: KdbxCredentialVerifier = KotpassKdbxCredentialVerifier(),
    private val accessPolicy: KeePassDatabaseAccessPolicy =
        SharedPreferencesKeePassDatabaseAccessPolicy(application),
    private val processCache: KdbxProcessCachePort = KdbxProcessCaches,
) : ActiveVaultRestoreTarget {
    override fun replaceWithVerifiedSnapshot(
        encryptedSnapshot: ByteArray,
        credentials: RestoreCredentialMaterial,
    ): RestoreCommitResult {
        if (databaseId <= 0L || !credentials.hasAnyMaterial) {
            return RestoreCommitResult.Failed(RestoreCommitFailure.IO)
        }
        val registered = ActiveVaultRuntime.registeredDatabase(databaseId)
            ?: return RestoreCommitResult.Failed(RestoreCommitFailure.IO)
        if (registered.source.readOnly ||
            accessPolicy.isReadOnly(databaseId) ||
            registered.row.resolvedActiveStorageLocation() != KeePassStorageLocation.INTERNAL
        ) {
            return RestoreCommitResult.Failed(RestoreCommitFailure.READ_ONLY)
        }
        val destination = resolveInternalFile(registered.row)
            ?: return RestoreCommitResult.Failed(RestoreCommitFailure.READ_ONLY)

        val expectedRevision = ActiveVaultRuntime.currentSessionSnapshot()
            ?.takeIf { it.databaseId == databaseId }
            ?.sourceRevision

        // Re-check before invalidating the live session so a race or bad
        // credential does not force a re-unlock of an unchanged vault.
        val preflight = try {
            verifier.verify(encryptedSnapshot, credentials)
        } catch (_: Exception) {
            KdbxVerificationResult.Unavailable()
        } catch (_: OutOfMemoryError) {
            KdbxVerificationResult.Unavailable("out-of-memory")
        }
        if (preflight !is KdbxVerificationResult.Verified) {
            return RestoreCommitResult.Failed(RestoreCommitFailure.VERIFICATION)
        }

        // No new lease can be minted and no further read/write can start while
        // the file is replaced. The restore re-opens explicitly below.
        //
        // The temporary revoke must not surface as an app-wide lock: the
        // transition parks the revocation and drops it when the reopen
        // succeeds. A failed reopen still lands the lock once the transition
        // ends, because the restore has already replaced a live vault.
        ActiveVaultRuntime.beginInternalTransition()
        try {
            ActiveVaultRuntime.lock()
            processCache.invalidate(databaseId)
            processCache.clearActiveDatabase(databaseId)

            val fileTarget = FileActiveVaultRestoreTarget(
                destination = destination,
                verifier = verifier,
                readOnly = false,
                expectedRevision = expectedRevision,
                restoredDatabaseId = databaseId,
                onCommitted = { material -> openRestoredVault(material) },
            )
            val result = fileTarget.replaceWithVerifiedSnapshot(encryptedSnapshot, credentials)
            processCache.invalidate(databaseId)
            processCache.clearActiveDatabase(databaseId)
            return result
        } finally {
            ActiveVaultRuntime.endInternalTransition()
        }
    }

    private fun openRestoredVault(credentials: RestoreCredentialMaterial): Boolean {
        val password = credentials.passwordCopy()
        val keyFileBytes = credentials.keyFileBytesCopy()
        try {
            val credential = when {
                password != null && keyFileBytes != null -> ActiveVaultCredential.PasswordAndKeyFile(
                    password = password.concatToString(),
                    keyFile = ActiveVaultKeyFile { keyFileBytes.copyOf() },
                )
                password != null -> ActiveVaultCredential.Password(password.concatToString())
                keyFileBytes != null -> ActiveVaultCredential.KeyFileOnly(
                    ActiveVaultKeyFile { keyFileBytes.copyOf() },
                )
                else -> return false
            }
            return ActiveVaultRuntime.openRegisteredDatabase(
                databaseId,
                credential,
            ) is ActiveVaultOpenResult.Opened
        } finally {
            password?.fill('\u0000')
            keyFileBytes?.fill(0)
        }
    }

    private fun resolveInternalFile(row: LocalKeePassDatabase): File? {
        val root = runCatching { application.filesDir.canonicalFile }.getOrNull() ?: return null
        val path = row.resolvedActiveFilePath().takeIf { it.isNotBlank() } ?: return null
        val file = runCatching { File(application.filesDir, path).canonicalFile }.getOrNull()
            ?: return null
        if (!file.path.startsWith(root.path + File.separator)) return null
        if (!file.isFile) return null
        return file
    }
}

/**
 * Platform-independent atomic file replacement used by the production restore
 * target and by JVM adapter tests.
 */
internal class FileActiveVaultRestoreTarget(
    private val destination: File,
    private val verifier: KdbxCredentialVerifier,
    private val readOnly: Boolean = false,
    private val expectedRevision: String? = null,
    private val restoredDatabaseId: Long? = null,
    private val onCommitted: (RestoreCredentialMaterial) -> Boolean = { true },
) : ActiveVaultRestoreTarget {
    override fun replaceWithVerifiedSnapshot(
        encryptedSnapshot: ByteArray,
        credentials: RestoreCredentialMaterial,
    ): RestoreCommitResult {
        if (readOnly) return RestoreCommitResult.Failed(RestoreCommitFailure.READ_ONLY)
        if (!destination.isFile) return RestoreCommitResult.Failed(RestoreCommitFailure.IO)

        val originalBytes = try {
            destination.readBytes()
        } catch (_: Exception) {
            return RestoreCommitResult.Failed(RestoreCommitFailure.IO)
        } catch (_: OutOfMemoryError) {
            return RestoreCommitResult.Failed(RestoreCommitFailure.IO)
        }
        try {
            if (expectedRevision != null &&
                KeePassSourceSafety.revisionOf(originalBytes).sha256 != expectedRevision
            ) {
                return RestoreCommitResult.Failed(RestoreCommitFailure.CONFLICT)
            }
            val verification = try {
                verifier.verify(encryptedSnapshot, credentials)
            } catch (_: Exception) {
                return RestoreCommitResult.Failed(RestoreCommitFailure.VERIFICATION)
            } catch (_: OutOfMemoryError) {
                return RestoreCommitResult.Failed(RestoreCommitFailure.VERIFICATION)
            }
            if (verification !is KdbxVerificationResult.Verified) {
                return RestoreCommitResult.Failed(RestoreCommitFailure.VERIFICATION)
            }

            val expectedNewRevision =
                KeePassSourceSafety.revisionOf(encryptedSnapshot).sha256
            val written = try {
                KeePassRawFileOperations.saveCopy(encryptedSnapshot, destination)
            } catch (_: Exception) {
                rollback(originalBytes)
                return RestoreCommitResult.Failed(RestoreCommitFailure.IO)
            } catch (_: OutOfMemoryError) {
                rollback(originalBytes)
                return RestoreCommitResult.Failed(RestoreCommitFailure.IO)
            }
            if (written.sha256 != expectedNewRevision) {
                rollback(originalBytes)
                return RestoreCommitResult.Failed(RestoreCommitFailure.IO)
            }

            val reopened = try {
                val writtenBytes = destination.readBytes()
                try {
                    verifier.verify(writtenBytes, credentials)
                } finally {
                    writtenBytes.fill(0)
                }
            } catch (_: Exception) {
                KdbxVerificationResult.Unavailable()
            }
            val opened = if (reopened is KdbxVerificationResult.Verified) {
                try {
                    onCommitted(credentials)
                } catch (_: Exception) {
                    false
                } catch (_: OutOfMemoryError) {
                    false
                }
            } else {
                false
            }
            if (!opened) {
                rollback(originalBytes)
                return RestoreCommitResult.Failed(RestoreCommitFailure.VERIFICATION)
            }
            return RestoreCommitResult.Committed(databaseId = restoredDatabaseId)
        } finally {
            originalBytes.fill(0)
        }
    }

    private fun rollback(originalBytes: ByteArray) {
        runCatching { KeePassRawFileOperations.saveCopy(originalBytes, destination) }
    }
}
