package takagi.ru.monica.backup

import java.io.ByteArrayOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ManualBackupServiceTest {
    @Test
    fun `backup writes one encrypted snapshot and allowlisted settings`() {
        val snapshotBytes = TestKdbx.bytes("vault-payload")
        val snapshot = FakeSnapshot(
            displayName = "Personal Vault",
            entryCount = 12,
            bytes = snapshotBytes,
        )
        val source = FakeSnapshotSource(snapshot)
        val service = ManualBackupService(
            snapshotSource = source,
            settingsSource = NonSecretSettingsSource {
                mapOf(
                    "app.locale" to "zh-CN",
                    "app.theme_mode" to "dark",
                    "app.auto_lock_minutes" to "5",
                )
            },
            clock = { 1_234_567L },
        )
        val output = ByteArrayOutputStream()

        val outcome = service.backup(databaseId = 42L, destination = output)

        assertTrue(outcome is ManualBackupOutcome.Success)
        val success = outcome as ManualBackupOutcome.Success
        assertEquals("Personal Vault", success.displayName)
        assertEquals(12, success.entryCount)
        assertEquals(snapshotBytes.size.toLong(), success.snapshotSizeBytes)
        assertEquals(sha256Hex(snapshotBytes), success.snapshotSha256)
        assertEquals(setOf("app.locale", "app.theme_mode", "app.auto_lock_minutes"), success.settingsKeys)
        assertTrue(snapshot.closed)
        assertEquals(1, source.openCount)

        val archive = output.toByteArray()
        assertEquals(success.archiveBytesWritten, archive.size.toLong())
        val entries = zipEntries(archive)
        assertEquals(setOf(ManualBackupArchive.SNAPSHOT_ENTRY, ManualBackupArchive.MANIFEST_ENTRY), entries.keys)
        assertArrayEquals(snapshotBytes, entries[ManualBackupArchive.SNAPSHOT_ENTRY]!!)

        val parsed = ManualBackupArchive.read(archive) as ManualBackupArchiveContent.SingleKdbx
        assertEquals(ManualBackupArchive.FORMAT, parsed.manifest.format)
        assertEquals(1_234_567L, parsed.manifest.createdAtEpochMs)
        assertEquals("zh-CN", parsed.manifest.settings["app.locale"])
        assertEquals(sha256Hex(snapshotBytes), parsed.manifest.vault.snapshotSha256)
        assertFalse(parsed.manifest.security.containsCredentialMaterial)
        assertFalse(parsed.manifest.security.containsKeyFileBytes)
        assertFalse(parsed.manifest.security.containsSessionCache)
    }

    @Test
    fun `backup rejects secret settings before writing any bytes`() {
        val snapshot = FakeSnapshot(bytes = TestKdbx.bytes("vault-payload"))
        val service = ManualBackupService(
            snapshotSource = FakeSnapshotSource(snapshot),
            settingsSource = NonSecretSettingsSource {
                mapOf(
                    "app.locale" to "zh-CN",
                    "masterPassword" to "hunter2",
                    "sessionToken" to "token-value",
                )
            },
        )
        val output = ByteArrayOutputStream()

        val outcome = service.backup(databaseId = 42L, destination = output)

        assertEquals(
            ManualBackupOutcome.Failed(ManualBackupFailureReason.SECRET_MATERIAL_REJECTED),
            outcome,
        )
        assertEquals(0, output.size())
        assertTrue(snapshot.closed)
    }

    @Test
    fun `backup never contains key file bytes or key file entries`() {
        val keyFileBytes = "KEYFILE-SECRET-MARKER-1234567890".toByteArray(Charsets.UTF_8)
        val hint = BackupKeyFileHint(
            required = true,
            displayName = "vault.key",
            uriHint = "content://com.example.provider/key/vault",
        )
        val snapshot = FakeSnapshot(
            keyFileHint = hint,
            bytes = TestKdbx.bytes("vault-payload"),
        )
        val service = ManualBackupService(
            snapshotSource = FakeSnapshotSource(snapshot),
            settingsSource = NonSecretSettingsSource { mapOf("app.locale" to "zh-CN") },
        )
        val output = ByteArrayOutputStream()

        val outcome = service.backup(databaseId = 42L, destination = output)

        assertTrue(outcome is ManualBackupOutcome.Success)
        val archive = output.toByteArray()
        assertEquals(-1, archive.indexOfNeedle(keyFileBytes))
        val entries = zipEntries(archive)
        assertEquals(setOf(ManualBackupArchive.SNAPSHOT_ENTRY, ManualBackupArchive.MANIFEST_ENTRY), entries.keys)
        assertTrue(entries.keys.none { it.lowercase().contains("key") })
        val manifest = entries[ManualBackupArchive.MANIFEST_ENTRY]!!.decodeToString()
        assertTrue(manifest.contains("vault.key"))
        assertFalse(manifest.contains("KEYFILE-SECRET-MARKER"))
        assertFalse(manifest.contains("keyFileBytes"))
        assertEquals(hint, (outcome as ManualBackupOutcome.Success).keyFileHint)
    }

    @Test
    fun `backup rejects plaintext snapshot`() {
        val snapshot = FakeSnapshot(bytes = "not-an-encrypted-kdbx".toByteArray())
        val service = ManualBackupService(FakeSnapshotSource(snapshot))
        val output = ByteArrayOutputStream()

        val outcome = service.backup(databaseId = 42L, destination = output)

        assertEquals(
            ManualBackupOutcome.Failed(ManualBackupFailureReason.NOT_AN_ENCRYPTED_KDBX),
            outcome,
        )
        assertEquals(0, output.size())
        assertTrue(snapshot.closed)
    }

    @Test
    fun `backup fails closed when the source is unavailable`() {
        val service = ManualBackupService(FakeSnapshotSource(null))
        val output = ByteArrayOutputStream()

        val outcome = service.backup(databaseId = 42L, destination = output)

        assertEquals(
            ManualBackupOutcome.Failed(ManualBackupFailureReason.SNAPSHOT_UNAVAILABLE),
            outcome,
        )
        assertEquals(0, output.size())
    }

    @Test
    fun `backup rejects a high entropy value under an allowlisted key`() {
        val service = ManualBackupService(
            snapshotSource = FakeSnapshotSource(FakeSnapshot(bytes = TestKdbx.bytes("vault"))),
            settingsSource = NonSecretSettingsSource { mapOf("app.locale" to "Z".repeat(128)) },
        )
        val output = ByteArrayOutputStream()

        val outcome = service.backup(databaseId = 42L, destination = output)

        assertEquals(
            ManualBackupOutcome.Failed(ManualBackupFailureReason.SECRET_MATERIAL_REJECTED),
            outcome,
        )
        assertEquals(0, output.size())
    }

    @Test
    fun `backup rejects a key file hint that smuggles credentials`() {
        val snapshot = FakeSnapshot(
            keyFileHint = BackupKeyFileHint(
                required = true,
                displayName = "vault.key",
                uriHint = "content://user:secret@provider/key",
            ),
            bytes = TestKdbx.bytes("vault"),
        )
        val service = ManualBackupService(FakeSnapshotSource(snapshot))
        val output = ByteArrayOutputStream()

        val outcome = service.backup(databaseId = 42L, destination = output)

        assertEquals(
            ManualBackupOutcome.Failed(ManualBackupFailureReason.INVALID_KEY_FILE_HINT),
            outcome,
        )
        assertEquals(0, output.size())
        assertTrue(snapshot.closed)
    }

    @Test
    fun `backup rejects an invalid database id`() {
        val service = ManualBackupService(FakeSnapshotSource(FakeSnapshot(bytes = TestKdbx.bytes("vault"))))

        val outcome = service.backup(databaseId = 0L, destination = ByteArrayOutputStream())

        assertEquals(
            ManualBackupOutcome.Failed(ManualBackupFailureReason.INVALID_REQUEST),
            outcome,
        )
    }
}
