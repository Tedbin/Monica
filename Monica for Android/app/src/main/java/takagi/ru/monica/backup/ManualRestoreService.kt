package takagi.ru.monica.backup

import java.io.InputStream
import java.util.UUID

/**
 * Manual restore of a single-KDBX backup or isolation of a legacy Monica backup.
 *
 * Invariants:
 *  - An explicit [RestoreCredentialMaterial] must be supplied. The service never
 *    reads the active vault session, stored password or remembered key file.
 *  - The archive checksum is verified before any credential attempt.
 *  - A wrong credential or failed commit never reports success and never calls
 *    the replacement port.
 *  - Legacy Monica business entries are staged in a transient isolation channel
 *    and are never written to Room or merged into the active KDBX.
 *  - A read-only destination can never become the writable active vault.
 */
class ManualRestoreService(
    private val verifier: KdbxCredentialVerifier,
    private val activeVaultTarget: ActiveVaultRestoreTarget,
    private val isolationChannel: LegacyMigrationIsolationChannel,
    private val legacyDecryptor: LegacyArchiveDecryptor? = MonicaLegacyBackupDecryptor(),
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /**
     * Verifies the archive and explicit credentials without replacing anything.
     * The UI uses this to show the exact entry count and required key file
     * before the user confirms the irreversible active-vault switch.
     */
    fun inspect(
        input: InputStream,
        credentials: RestoreCredentialMaterial?,
        target: ManualRestoreTarget = ManualRestoreTarget(),
    ): ManualRestoreInspection {
        if (credentials == null || !credentials.hasAnyMaterial) {
            return ManualRestoreInspection.Failed(ManualRestoreFailureReason.CREDENTIALS_REQUIRED)
        }

        var content = ManualBackupArchive.read(input)
        if (content is ManualBackupArchiveContent.EncryptedLegacy) {
            content = decryptLegacy(content, credentials)
        }

        return when (val parsed = content) {
            is ManualBackupArchiveContent.SingleKdbx ->
                inspectSingleKdbx(parsed, credentials, target)
            is ManualBackupArchiveContent.Legacy -> {
                val count = LegacyBackupClassifier.collectBusinessEntries(parsed.entries).size
                if (count == 0) {
                    ManualRestoreInspection.Failed(ManualRestoreFailureReason.NOTHING_TO_ISOLATE)
                } else {
                    ManualRestoreInspection.Legacy(legacyEntryCount = count)
                }
            }
            is ManualBackupArchiveContent.Invalid ->
                ManualRestoreInspection.Failed(mapInvalidReason(parsed.reason))
            is ManualBackupArchiveContent.EncryptedLegacy ->
                ManualRestoreInspection.Failed(ManualRestoreFailureReason.UNSUPPORTED_ARCHIVE)
            ManualBackupArchiveContent.Unrecognized ->
                ManualRestoreInspection.Failed(ManualRestoreFailureReason.UNRECOGNIZED_ARCHIVE)
        }
    }

    private fun inspectSingleKdbx(
        archive: ManualBackupArchiveContent.SingleKdbx,
        credentials: RestoreCredentialMaterial,
        target: ManualRestoreTarget,
    ): ManualRestoreInspection {
        if (target.readOnly) {
            return ManualRestoreInspection.Failed(ManualRestoreFailureReason.READ_ONLY_DESTINATION)
        }
        val manifest = archive.manifest
        if (manifest.vault.keyFile?.required == true && !credentials.hasKeyFile) {
            return ManualRestoreInspection.Failed(ManualRestoreFailureReason.KEY_FILE_REQUIRED)
        }
        val verification = try {
            verifier.verify(archive.snapshotBytes, credentials)
        } catch (_: Exception) {
            return ManualRestoreInspection.Failed(ManualRestoreFailureReason.VERIFIER_UNAVAILABLE)
        }
        return when (verification) {
            is KdbxVerificationResult.Verified -> ManualRestoreInspection.SingleKdbx(
                displayName = manifest.vault.displayName,
                entryCount = manifest.vault.entryCount,
                verifiedEntryCount = verification.entryCount.coerceAtLeast(0),
                snapshotSha256 = manifest.vault.snapshotSha256,
                settings = manifest.settings,
                keyFileHint = manifest.vault.keyFile,
            )
            KdbxVerificationResult.WrongCredentials ->
                ManualRestoreInspection.Failed(ManualRestoreFailureReason.CREDENTIAL_REJECTED)
            KdbxVerificationResult.CorruptOrUnsupported ->
                ManualRestoreInspection.Failed(ManualRestoreFailureReason.INTEGRITY_FAILURE)
            is KdbxVerificationResult.Unavailable ->
                ManualRestoreInspection.Failed(ManualRestoreFailureReason.VERIFIER_UNAVAILABLE)
        }
    }

    fun restore(
        input: InputStream,
        credentials: RestoreCredentialMaterial?,
        target: ManualRestoreTarget = ManualRestoreTarget(),
    ): ManualRestoreOutcome {
        if (credentials == null || !credentials.hasAnyMaterial) {
            return ManualRestoreOutcome.Failed(ManualRestoreFailureReason.CREDENTIALS_REQUIRED)
        }

        var content = ManualBackupArchive.read(input)
        if (content is ManualBackupArchiveContent.EncryptedLegacy) {
            content = decryptLegacy(content, credentials)
        }

        return when (val parsed = content) {
            is ManualBackupArchiveContent.SingleKdbx -> restoreSingleKdbx(parsed, credentials, target)
            is ManualBackupArchiveContent.Legacy -> isolateLegacy(parsed, target)
            is ManualBackupArchiveContent.Invalid -> ManualRestoreOutcome.Failed(
                reason = mapInvalidReason(parsed.reason),
            )
            is ManualBackupArchiveContent.EncryptedLegacy ->
                ManualRestoreOutcome.Failed(ManualRestoreFailureReason.UNSUPPORTED_ARCHIVE)
            ManualBackupArchiveContent.Unrecognized ->
                ManualRestoreOutcome.Failed(ManualRestoreFailureReason.UNRECOGNIZED_ARCHIVE)
        }
    }

    private fun decryptLegacy(
        encrypted: ManualBackupArchiveContent.EncryptedLegacy,
        credentials: RestoreCredentialMaterial,
    ): ManualBackupArchiveContent {
        if (!credentials.hasPassword) {
            return ManualBackupArchiveContent.Invalid(ArchiveInvalidReason.LEGACY_PASSWORD_REQUIRED)
        }
        val decryptor = legacyDecryptor
            ?: return ManualBackupArchiveContent.Invalid(ArchiveInvalidReason.LEGACY_PASSWORD_REQUIRED)
        return when (val result = decryptor.decrypt(encrypted.encryptedBytes, credentials)) {
            is LegacyDecryptionResult.Decrypted -> {
                val decrypted = result.archiveBytes
                try {
                    ManualBackupArchive.read(decrypted)
                } finally {
                    // The decrypted ZIP is plaintext application data. It stays in
                    // memory for the duration of this call and is wiped afterwards.
                    decrypted.fill(0)
                }
            }
            LegacyDecryptionResult.PasswordRequired ->
                ManualBackupArchiveContent.Invalid(ArchiveInvalidReason.LEGACY_PASSWORD_REQUIRED)
            LegacyDecryptionResult.WrongCredentials ->
                ManualBackupArchiveContent.Invalid(ArchiveInvalidReason.LEGACY_CREDENTIAL_REJECTED)
            LegacyDecryptionResult.Unsupported ->
                ManualBackupArchiveContent.Invalid(ArchiveInvalidReason.UNSUPPORTED_FORMAT)
            is LegacyDecryptionResult.Failed ->
                ManualBackupArchiveContent.Invalid(ArchiveInvalidReason.LEGACY_DECRYPTION_FAILED)
        }
    }

    private fun restoreSingleKdbx(
        archive: ManualBackupArchiveContent.SingleKdbx,
        credentials: RestoreCredentialMaterial,
        target: ManualRestoreTarget,
    ): ManualRestoreOutcome {
        if (target.readOnly) {
            return ManualRestoreOutcome.Failed(ManualRestoreFailureReason.READ_ONLY_DESTINATION)
        }
        val manifest = archive.manifest
        if (manifest.vault.keyFile?.required == true && !credentials.hasKeyFile) {
            return ManualRestoreOutcome.Failed(ManualRestoreFailureReason.KEY_FILE_REQUIRED)
        }

        val verification = try {
            verifier.verify(archive.snapshotBytes, credentials)
        } catch (_: Exception) {
            return ManualRestoreOutcome.Failed(ManualRestoreFailureReason.VERIFIER_UNAVAILABLE)
        }
        when (verification) {
            is KdbxVerificationResult.Verified -> Unit
            KdbxVerificationResult.WrongCredentials ->
                return ManualRestoreOutcome.Failed(ManualRestoreFailureReason.CREDENTIAL_REJECTED)
            KdbxVerificationResult.CorruptOrUnsupported ->
                return ManualRestoreOutcome.Failed(ManualRestoreFailureReason.INTEGRITY_FAILURE)
            is KdbxVerificationResult.Unavailable ->
                return ManualRestoreOutcome.Failed(ManualRestoreFailureReason.VERIFIER_UNAVAILABLE)
        }

        val commit = try {
            activeVaultTarget.replaceWithVerifiedSnapshot(archive.snapshotBytes, credentials)
        } catch (_: Exception) {
            return ManualRestoreOutcome.Failed(ManualRestoreFailureReason.COMMIT_FAILED)
        }
        return when (commit) {
            is RestoreCommitResult.Committed -> ManualRestoreOutcome.Restored(
                displayName = manifest.vault.displayName,
                verifiedEntryCount = (verification as KdbxVerificationResult.Verified)
                    .entryCount.coerceAtLeast(0),
                snapshotSha256 = manifest.vault.snapshotSha256,
                settings = manifest.settings,
                keyFileHint = manifest.vault.keyFile,
                databaseId = commit.databaseId,
            )
            is RestoreCommitResult.Failed -> ManualRestoreOutcome.Failed(
                reason = when (commit.reason) {
                    RestoreCommitFailure.READ_ONLY ->
                        ManualRestoreFailureReason.READ_ONLY_DESTINATION
                    else -> ManualRestoreFailureReason.COMMIT_FAILED
                },
            )
        }
    }

    private fun isolateLegacy(
        archive: ManualBackupArchiveContent.Legacy,
        target: ManualRestoreTarget,
    ): ManualRestoreOutcome {
        val businessEntries = LegacyBackupClassifier.collectBusinessEntries(archive.entries)
        if (businessEntries.isEmpty()) {
            return ManualRestoreOutcome.Failed(ManualRestoreFailureReason.NOTHING_TO_ISOLATE)
        }
        val batch = LegacyIsolationBatch(
            batchId = UUID.randomUUID().toString(),
            sourceLabel = target.label?.trim()?.take(MAX_SOURCE_LABEL_LENGTH),
            receivedAtEpochMs = clock(),
            entries = businessEntries,
        )
        return try {
            ManualRestoreOutcome.LegacyEntriesIsolated(isolationChannel.stage(batch))
        } catch (_: Exception) {
            businessEntries.forEach { it.bytes.fill(0) }
            ManualRestoreOutcome.Failed(ManualRestoreFailureReason.LEGACY_ISOLATION_FAILED)
        }
    }

    private fun mapInvalidReason(reason: ArchiveInvalidReason): ManualRestoreFailureReason =
        when (reason) {
            ArchiveInvalidReason.ENTRY_TOO_LARGE ->
                ManualRestoreFailureReason.ARCHIVE_TOO_LARGE
            ArchiveInvalidReason.UNSUPPORTED_FORMAT ->
                ManualRestoreFailureReason.UNSUPPORTED_ARCHIVE
            ArchiveInvalidReason.LEGACY_PASSWORD_REQUIRED ->
                ManualRestoreFailureReason.LEGACY_DECRYPTION_REQUIRED
            ArchiveInvalidReason.LEGACY_CREDENTIAL_REJECTED ->
                ManualRestoreFailureReason.CREDENTIAL_REJECTED
            ArchiveInvalidReason.LEGACY_DECRYPTION_FAILED ->
                ManualRestoreFailureReason.LEGACY_DECRYPTION_FAILED
            ArchiveInvalidReason.MALFORMED_ZIP,
            ArchiveInvalidReason.UNSAFE_ENTRY_PATH,
            ArchiveInvalidReason.DUPLICATE_ENTRY ->
                ManualRestoreFailureReason.UNRECOGNIZED_ARCHIVE
            ArchiveInvalidReason.MANIFEST_INVALID,
            ArchiveInvalidReason.SNAPSHOT_MISSING,
            ArchiveInvalidReason.SNAPSHOT_NOT_KDBX,
            ArchiveInvalidReason.CHECKSUM_MISMATCH,
            ArchiveInvalidReason.UNEXPECTED_ENTRY,
            ArchiveInvalidReason.SECRET_MATERIAL_PRESENT ->
                ManualRestoreFailureReason.INTEGRITY_FAILURE
        }

    private companion object {
        const val MAX_SOURCE_LABEL_LENGTH = 256
    }
}
