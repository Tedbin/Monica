package takagi.ru.monica.backup

import java.io.OutputStream

/**
 * Manual, user-initiated encrypted backup of the single active KDBX.
 *
 * The service only consumes a read-only encrypted snapshot and a caller-provided
 * allowlist of non-secret settings. It has no credential, key file, session or
 * Room dependency, so there is no path for unlock material to enter the archive.
 */
class ManualBackupService(
    private val snapshotSource: ManualBackupSnapshotSource,
    private val settingsSource: NonSecretSettingsSource = NonSecretSettingsSource.Empty,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    fun backup(databaseId: Long, destination: OutputStream): ManualBackupOutcome {
        if (databaseId <= 0L) {
            return ManualBackupOutcome.Failed(ManualBackupFailureReason.INVALID_REQUEST)
        }

        val snapshot = try {
            snapshotSource.openReadOnlySnapshot(databaseId)
        } catch (_: Exception) {
            null
        } ?: return ManualBackupOutcome.Failed(ManualBackupFailureReason.SNAPSHOT_UNAVAILABLE)

        return snapshot.use { source ->
            val settings = try {
                BackupSettingsPolicy.sanitize(settingsSource.readNonSecretSettings())
            } catch (_: BackupSecretMaterialException) {
                return@use ManualBackupOutcome.Failed(ManualBackupFailureReason.SECRET_MATERIAL_REJECTED)
            } catch (_: Exception) {
                return@use ManualBackupOutcome.Failed(ManualBackupFailureReason.SECRET_MATERIAL_REJECTED)
            }

            val keyFileHint = try {
                BackupKeyFileHintPolicy.sanitize(source.keyFileHint)
            } catch (_: Exception) {
                return@use ManualBackupOutcome.Failed(ManualBackupFailureReason.INVALID_KEY_FILE_HINT)
            }

            try {
                val written = ManualBackupArchive.write(
                    output = destination,
                    snapshot = source.encryptedStream,
                    displayName = source.displayName,
                    entryCount = source.entryCount,
                    keyFileHint = keyFileHint,
                    settings = settings,
                    createdAtEpochMs = clock(),
                )
                ManualBackupOutcome.Success(
                    displayName = written.manifest.vault.displayName,
                    entryCount = written.manifest.vault.entryCount,
                    snapshotSizeBytes = written.snapshotSizeBytes,
                    snapshotSha256 = written.snapshotSha256,
                    keyFileHint = written.manifest.vault.keyFile,
                    settingsKeys = written.manifest.settings.keys.toSet(),
                    archiveBytesWritten = written.archiveBytesWritten,
                )
            } catch (_: NotKdbxSnapshotException) {
                ManualBackupOutcome.Failed(ManualBackupFailureReason.NOT_AN_ENCRYPTED_KDBX)
            } catch (_: ArchiveTooLargeException) {
                ManualBackupOutcome.Failed(ManualBackupFailureReason.ARCHIVE_TOO_LARGE)
            } catch (_: BackupSecretMaterialException) {
                ManualBackupOutcome.Failed(ManualBackupFailureReason.SECRET_MATERIAL_REJECTED)
            } catch (_: InvalidBackupKeyFileHintException) {
                ManualBackupOutcome.Failed(ManualBackupFailureReason.INVALID_KEY_FILE_HINT)
            } catch (_: Exception) {
                ManualBackupOutcome.Failed(ManualBackupFailureReason.WRITE_FAILED)
            }
        }
    }
}
