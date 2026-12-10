package takagi.ru.monica.backup

import java.io.ByteArrayInputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ManualRestoreServiceTest {
    @Test
    fun `restore requires explicit credentials`() {
        val verifier = FakeVerifier()
        val target = FakeRestoreTarget()
        val service = service(verifier, target)

        val outcome = service.restore(
            input = ByteArrayInputStream(buildBackupArchive()),
            credentials = null,
        )

        assertEquals(
            ManualRestoreOutcome.Failed(ManualRestoreFailureReason.CREDENTIALS_REQUIRED),
            outcome,
        )
        assertEquals(0, verifier.calls)
        assertEquals(0, target.calls)
        assertEquals("existing-vault", target.existingVault)
    }

    @Test
    fun `empty credential material is rejected before any archive work`() {
        val verifier = FakeVerifier()
        val target = FakeRestoreTarget()
        val service = service(verifier, target)

        val outcome = service.restore(
            input = ByteArrayInputStream(buildBackupArchive()),
            credentials = RestoreCredentialMaterial.fromPassword(""),
        )

        assertEquals(
            ManualRestoreOutcome.Failed(ManualRestoreFailureReason.CREDENTIALS_REQUIRED),
            outcome,
        )
        assertEquals(0, verifier.calls)
        assertEquals(0, target.calls)
    }

    @Test
    fun `wrong credentials never replace the active vault`() {
        val verifier = FakeVerifier()
        val target = FakeRestoreTarget()
        val service = service(verifier, target)

        val outcome = service.restore(
            input = ByteArrayInputStream(buildBackupArchive()),
            credentials = RestoreCredentialMaterial.fromPassword("wrong"),
        )

        assertEquals(
            ManualRestoreOutcome.Failed(ManualRestoreFailureReason.CREDENTIAL_REJECTED),
            outcome,
        )
        assertEquals(1, verifier.calls)
        assertEquals(0, target.calls)
        assertEquals("existing-vault", target.existingVault)
        assertNull(target.receivedSnapshot)
    }

    @Test
    fun `correct credentials replace the vault exactly once with the same snapshot`() {
        val snapshotBytes = TestKdbx.bytes("snapshot-payload")
        val verifier = FakeVerifier(expectedPassword = "correct")
        val target = FakeRestoreTarget()
        val service = service(verifier, target)

        val outcome = service.restore(
            input = ByteArrayInputStream(buildBackupArchive(snapshotBytes = snapshotBytes)),
            credentials = RestoreCredentialMaterial.fromPassword("correct"),
        )

        assertTrue(outcome is ManualRestoreOutcome.Restored)
        val restored = outcome as ManualRestoreOutcome.Restored
        assertEquals("Test Vault", restored.displayName)
        assertEquals(3, restored.verifiedEntryCount)
        assertEquals(sha256Hex(snapshotBytes), restored.snapshotSha256)
        assertEquals(mapOf("app.locale" to "zh-CN"), restored.settings)
        assertEquals(7L, restored.databaseId ?: -1L)
        assertEquals(1, verifier.calls)
        assertEquals(1, target.calls)
        assertArrayEquals(snapshotBytes, target.receivedSnapshot!!)
        assertEquals("replaced", target.existingVault)
    }

    @Test
    fun `tampered snapshot fails integrity before verification and replacement`() {
        val snapshotBytes = TestKdbx.bytes("snapshot-payload")
        val verifier = FakeVerifier()
        val target = FakeRestoreTarget()
        val service = service(verifier, target)
        val tampered = rewriteZipEntry(
            buildBackupArchive(snapshotBytes = snapshotBytes),
            ManualBackupArchive.SNAPSHOT_ENTRY,
            snapshotBytes + byteArrayOf(0x01),
        )

        val outcome = service.restore(
            input = ByteArrayInputStream(tampered),
            credentials = RestoreCredentialMaterial.fromPassword("correct"),
        )

        assertEquals(
            ManualRestoreOutcome.Failed(ManualRestoreFailureReason.INTEGRITY_FAILURE),
            outcome,
        )
        assertEquals(0, verifier.calls)
        assertEquals(0, target.calls)
        assertEquals("existing-vault", target.existingVault)
    }

    @Test
    fun `read-only destination is rejected before verification`() {
        val verifier = FakeVerifier()
        val target = FakeRestoreTarget()
        val service = service(verifier, target)

        val outcome = service.restore(
            input = ByteArrayInputStream(buildBackupArchive()),
            credentials = RestoreCredentialMaterial.fromPassword("correct"),
            target = ManualRestoreTarget(readOnly = true, label = "read-only backup"),
        )

        assertEquals(
            ManualRestoreOutcome.Failed(ManualRestoreFailureReason.READ_ONLY_DESTINATION),
            outcome,
        )
        assertEquals(0, verifier.calls)
        assertEquals(0, target.calls)
        assertEquals("existing-vault", target.existingVault)
    }

    @Test
    fun `replacement failure is never reported as success`() {
        val verifier = FakeVerifier()
        val target = FakeRestoreTarget(result = RestoreCommitResult.Failed(RestoreCommitFailure.IO))
        val service = service(verifier, target)

        val outcome = service.restore(
            input = ByteArrayInputStream(buildBackupArchive()),
            credentials = RestoreCredentialMaterial.fromPassword("correct"),
        )

        assertEquals(
            ManualRestoreOutcome.Failed(ManualRestoreFailureReason.COMMIT_FAILED),
            outcome,
        )
        assertEquals(1, verifier.calls)
        assertEquals(1, target.calls)
        assertEquals("existing-vault", target.existingVault)
    }

    @Test
    fun `legacy Monica business entries are isolated and never restored`() {
        val verifier = FakeVerifier()
        val target = FakeRestoreTarget()
        val channel = InMemoryLegacyMigrationIsolationChannel()
        val service = ManualRestoreService(verifier, target, channel)
        val archive = legacyZip(
            mapOf(
                "folders/Personal/passwords/password_1_1.json" to "{\"title\":\"mail\"}".toByteArray(),
                "folders/Personal/notes/note_2_1.json" to "{\"title\":\"note\"}".toByteArray(),
                "folders/Personal/bank_cards/card_3_1.json" to "{\"title\":\"card\"}".toByteArray(),
                "attachments/blob-1.enc" to byteArrayOf(1, 2, 3),
                "monica_config/webdav_connection.json" to "{\"password\":\"legacy\"}".toByteArray(),
            )
        )

        val outcome = service.restore(
            input = ByteArrayInputStream(archive),
            credentials = RestoreCredentialMaterial.fromPassword("explicit"),
            target = ManualRestoreTarget(label = "legacy.monicabackup"),
        )

        assertTrue(outcome is ManualRestoreOutcome.LegacyEntriesIsolated)
        val receipt = (outcome as ManualRestoreOutcome.LegacyEntriesIsolated).receipt
        assertEquals(4, receipt.totalEntries)
        assertEquals(1, receipt.countsByKind[LegacyEntryKind.PASSWORD])
        assertEquals(1, receipt.countsByKind[LegacyEntryKind.NOTE])
        assertEquals(1, receipt.countsByKind[LegacyEntryKind.CARD_WALLET])
        assertEquals(1, receipt.countsByKind[LegacyEntryKind.ATTACHMENT])
        assertNull(receipt.countsByKind[LegacyEntryKind.APP_CONFIG])
        assertTrue(receipt.transientOnly)
        assertEquals(0, verifier.calls)
        assertEquals(0, target.calls)
        assertEquals("existing-vault", target.existingVault)
        assertEquals(1, channel.stagedBatchCount())
        val batch = channel.getBatch(receipt.batchId)
        assertNotNull(batch)
        assertTrue(batch!!.entries.none { it.kind == LegacyEntryKind.APP_CONFIG })
        assertTrue(batch.entries.none { it.path.contains("webdav_connection") })
    }

    @Test
    fun `legacy archive without explicit credentials is rejected before staging`() {
        val verifier = FakeVerifier()
        val target = FakeRestoreTarget()
        val channel = InMemoryLegacyMigrationIsolationChannel()
        val service = ManualRestoreService(verifier, target, channel)
        val archive = legacyZip(
            mapOf("folders/Personal/passwords/password_1_1.json" to "{}".toByteArray())
        )

        val outcome = service.restore(input = ByteArrayInputStream(archive), credentials = null)

        assertEquals(
            ManualRestoreOutcome.Failed(ManualRestoreFailureReason.CREDENTIALS_REQUIRED),
            outcome,
        )
        assertEquals(0, channel.stagedBatchCount())
    }

    @Test
    fun `encrypted legacy archive requires the original password`() {
        val verifier = FakeVerifier()
        val target = FakeRestoreTarget()
        val channel = InMemoryLegacyMigrationIsolationChannel()
        val service = ManualRestoreService(verifier, target, channel)
        val zip = legacyZip(
            mapOf("folders/Personal/passwords/password_1_1.json" to "{}".toByteArray())
        )
        val encrypted = encryptLegacyZip(zip, "legacy-correct")

        val wrong = service.restore(
            input = ByteArrayInputStream(encrypted),
            credentials = RestoreCredentialMaterial.fromPassword("legacy-wrong"),
        )
        assertEquals(
            ManualRestoreOutcome.Failed(ManualRestoreFailureReason.CREDENTIAL_REJECTED),
            wrong,
        )
        assertEquals(0, channel.stagedBatchCount())
        assertEquals(0, verifier.calls)
        assertEquals(0, target.calls)

        val correct = service.restore(
            input = ByteArrayInputStream(encrypted),
            credentials = RestoreCredentialMaterial.fromPassword("legacy-correct"),
        )
        assertTrue(correct is ManualRestoreOutcome.LegacyEntriesIsolated)
        assertEquals(1, (correct as ManualRestoreOutcome.LegacyEntriesIsolated).receipt.totalEntries)
        assertEquals(1, channel.stagedBatchCount())
        assertEquals(0, verifier.calls)
        assertEquals(0, target.calls)
    }

    @Test
    fun `encrypted legacy archive with only a key file is rejected`() {
        val verifier = FakeVerifier()
        val target = FakeRestoreTarget()
        val channel = InMemoryLegacyMigrationIsolationChannel()
        val service = ManualRestoreService(verifier, target, channel)
        val encrypted = encryptLegacyZip(
            legacyZip(mapOf("folders/Personal/passwords/password_1_1.json" to "{}".toByteArray())),
            "legacy-correct",
        )

        val outcome = service.restore(
            input = ByteArrayInputStream(encrypted),
            credentials = RestoreCredentialMaterial.fromKeyFile(byteArrayOf(1, 2, 3)),
        )

        assertEquals(
            ManualRestoreOutcome.Failed(ManualRestoreFailureReason.LEGACY_DECRYPTION_REQUIRED),
            outcome,
        )
        assertEquals(0, channel.stagedBatchCount())
    }

    @Test
    fun `key file requirement blocks password-only restore`() {
        val verifier = FakeVerifier()
        val target = FakeRestoreTarget()
        val service = service(verifier, target)
        val archive = buildBackupArchive(
            keyFileHint = BackupKeyFileHint(required = true, displayName = "vault.key"),
        )

        val outcome = service.restore(
            input = ByteArrayInputStream(archive),
            credentials = RestoreCredentialMaterial.fromPassword("correct"),
        )

        assertEquals(
            ManualRestoreOutcome.Failed(ManualRestoreFailureReason.KEY_FILE_REQUIRED),
            outcome,
        )
        assertEquals(0, verifier.calls)
        assertEquals(0, target.calls)
    }

    @Test
    fun `combined password and key file credentials reach the verifier`() {
        val keyFile = "external-key-file".toByteArray()
        val verifier = FakeVerifier(expectedPassword = "correct", expectedKeyFile = keyFile)
        val target = FakeRestoreTarget()
        val service = service(verifier, target)
        val archive = buildBackupArchive(
            keyFileHint = BackupKeyFileHint(required = true, displayName = "vault.key"),
        )

        val outcome = service.restore(
            input = ByteArrayInputStream(archive),
            credentials = RestoreCredentialMaterial.fromPasswordAndKeyFile("correct", keyFile),
        )

        assertTrue(outcome is ManualRestoreOutcome.Restored)
        assertEquals(1, verifier.calls)
        assertEquals("correct", verifier.lastPassword)
        assertTrue(verifier.lastHadKeyFile)
        assertEquals(1, target.calls)
    }

    @Test
    fun `verifier failures fail closed without replacement`() {
        val target = FakeRestoreTarget()
        val service = ManualRestoreService(
            verifier = KdbxCredentialVerifier { _, _ -> throw IllegalStateException("secret failure") },
            activeVaultTarget = target,
            isolationChannel = InMemoryLegacyMigrationIsolationChannel(),
        )

        val outcome = service.restore(
            input = ByteArrayInputStream(buildBackupArchive()),
            credentials = RestoreCredentialMaterial.fromPassword("correct"),
        )

        assertEquals(
            ManualRestoreOutcome.Failed(ManualRestoreFailureReason.VERIFIER_UNAVAILABLE),
            outcome,
        )
        assertEquals(0, target.calls)
        assertEquals("existing-vault", target.existingVault)
    }

    @Test
    fun `unknown archive is rejected`() {
        val verifier = FakeVerifier()
        val target = FakeRestoreTarget()
        val service = service(verifier, target)

        val outcome = service.restore(
            input = ByteArrayInputStream("not a backup".toByteArray()),
            credentials = RestoreCredentialMaterial.fromPassword("correct"),
        )

        assertEquals(
            ManualRestoreOutcome.Failed(ManualRestoreFailureReason.UNRECOGNIZED_ARCHIVE),
            outcome,
        )
        assertEquals(0, verifier.calls)
        assertEquals(0, target.calls)
    }

    @Test
    fun `credential material redacts secrets and closes empty`() {
        val credentials = RestoreCredentialMaterial.fromPasswordAndKeyFile(
            password = "super-secret-password",
            keyFileBytes = "super-secret-key-file".toByteArray(),
        )

        assertFalse(credentials.toString().contains("super-secret"))
        assertTrue(credentials.hasPassword)
        assertTrue(credentials.hasKeyFile)

        credentials.close()

        assertFalse(credentials.hasPassword)
        assertFalse(credentials.hasKeyFile)
        assertFalse(credentials.hasAnyMaterial)
    }

    private fun service(
        verifier: KdbxCredentialVerifier,
        target: ActiveVaultRestoreTarget,
        channel: LegacyMigrationIsolationChannel = InMemoryLegacyMigrationIsolationChannel(),
    ): ManualRestoreService = ManualRestoreService(verifier, target, channel)
}
